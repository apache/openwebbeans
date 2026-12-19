/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.bce;

import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.Discovery;
import jakarta.enterprise.inject.build.compatible.spi.Enhancement;
import jakarta.enterprise.inject.build.compatible.spi.FieldConfig;
import jakarta.enterprise.inject.build.compatible.spi.InterceptorInfo;
import jakarta.enterprise.inject.build.compatible.spi.MethodConfig;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.build.compatible.spi.Registration;
import jakarta.enterprise.inject.build.compatible.spi.SkipIfPortableExtensionPresent;
import jakarta.enterprise.inject.build.compatible.spi.Synthesis;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanCreator;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanDisposer;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticObserver;
import jakarta.enterprise.inject.build.compatible.spi.Validation;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.Interceptor;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessBean;
import jakarta.enterprise.inject.spi.ProcessObserverMethod;
import jakarta.enterprise.inject.spi.ProcessSyntheticAnnotatedType;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.declarations.FieldInfo;

import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.spi.BdaScannerService;
import org.apache.webbeans.spi.BeanArchiveService;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.WebBeansUtil;

/** Bridges the five build compatible extension phases to the CDI Full lifecycle. */
public class BceExtension implements Extension
{
    private final Map<Class<? extends Annotation>, List<ExtensionMethod>> phases = new HashMap<>();
    private final List<Class<? extends AlterableContext>> contexts = new ArrayList<>();
    private Set<Class<?>> excluded;
    private final ExtensionMessages messages = new ExtensionMessages();
    private final InvokerFactoryImpl invokers = new InvokerFactoryImpl();

    private List<ExtensionMethod> methods(Class<? extends Annotation> phase)
    {
        return phases.getOrDefault(phase, List.of());
    }

    void discover(@Observes BeforeBeanDiscovery event, BeanManager manager)
    {
        ClassLoader loader = WebBeansUtil.getCurrentClassLoader();
        ServiceLoader.load(BuildCompatibleExtension.class, loader).stream()
                .filter(provider -> !skip(provider.type(), manager))
                .forEach(provider -> ExtensionMethod.collect(provider.get(), phases));
        phases.values().forEach(methods -> methods.sort(Comparator.comparingInt(ExtensionMethod::priority)));

        if (phases.isEmpty())
        {
            return;
        }

        // Invokers can obtain a BeanManager and destroy selected dependents through the parent lookup.
        WebBeansContext context = WebBeansContext.currentInstance();
        context.getBeanManagerImpl().setInstanceFactory(() -> new Lookup().open(context, null));

        // A managed lookup ties dependent objects obtained by a creator to the synthetic bean's lifetime.
        event.addAnnotatedType(Lookup.class, Lookup.class.getName()).add(Dependent.Literal.INSTANCE);
        DiscoveryServices services = new DiscoveryServices(event, manager, contexts);
        methods(Discovery.class).forEach(method -> method.invoke(messages, services));
        services.register();
    }

    // CDI 4.1 section 24.1. An extension archive without beans.xml is not an implicit bean archive.
    // OWB identifies explicit archives by their descriptor URL and implicit ones by the archive root.
    private Set<Class<?>> extensionArchiveClasses()
    {
        Set<Class<?>> classes = new HashSet<>();
        WebBeansContext context = WebBeansContext.currentInstance();
        if (context.getScannerService() instanceof BdaScannerService scanner)
        {
            BeanArchiveService archives = context.getBeanArchiveService();
            for (URL archive : implicitExtensionArchives(WebBeansUtil.getCurrentClassLoader(), archives.getRegisteredBeanArchives()))
            {
                classes.addAll(scanner.getBeanClassesPerBda().getOrDefault(archives.getBeanArchiveInformation(archive), Set.of()));
            }
        }
        return classes;
    }

    static List<URL> implicitExtensionArchives(ClassLoader loader, Set<URL> archives)
    {
        String service = "META-INF/services/" + BuildCompatibleExtension.class.getName();
        Set<String> roots = loader.resources(service).map(URL::toExternalForm)
                .filter(resource -> resource.endsWith(service))
                .map(resource -> archiveRoot(resource.substring(0, resource.length() - service.length()))).collect(Collectors.toSet());
        if (roots.isEmpty())
        {
            return List.of();
        }
        // DefaultBeanArchiveService merges WEB-INF/beans.xml into the separately registered classes directory.
        boolean webDescriptor = archives.stream().anyMatch(archive -> archive.toExternalForm().endsWith("/WEB-INF/beans.xml"));
        return archives.stream().filter(archive ->
        {
            String root = archiveRoot(archive.toExternalForm());
            return roots.contains(root) && !(webDescriptor && (root.endsWith("/WEB-INF/classes") || root.endsWith("/target/classes")));
        }).toList();
    }

    // A class loader reports the same archive as file:/x.jar, jar:file:/x.jar!/ or file:/classes/.
    private static String archiveRoot(String location)
    {
        String root = location.startsWith("jar:") ? location.substring(4) : location;
        if (root.endsWith("!/"))
        {
            return root.substring(0, root.length() - 2);
        }
        return root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
    }

    private boolean skip(Class<?> extension, BeanManager manager)
    {
        SkipIfPortableExtensionPresent skip = extension.getAnnotation(SkipIfPortableExtensionPresent.class);
        if (skip != null)
        {
            try
            {
                manager.getExtension(skip.value());
                return true;
            }
            catch (IllegalArgumentException | TypeNotPresentException absent)
            {
                // A portable extension on the class path need not be registered in this deployment.
            }
        }
        return false;
    }

    void enhance(@Observes ProcessAnnotatedType<?> event)
    {
        // Reading the scanner during BeforeBeanDiscovery would freeze discovery before extensions add stereotypes and scopes.
        if (excluded == null)
        {
            excluded = extensionArchiveClasses();
        }
        AnnotatedType<?> type = event.getAnnotatedType();
        Class<?> clazz = type.getJavaClass();
        if ((excluded.contains(clazz) && !(event instanceof ProcessSyntheticAnnotatedType<?>))
                || BuildCompatibleExtension.class.isAssignableFrom(clazz) || SyntheticBeanCreator.class.isAssignableFrom(clazz)
                || SyntheticBeanDisposer.class.isAssignableFrom(clazz) || SyntheticObserver.class.isAssignableFrom(clazz) || contexts.contains(clazz))
        {
            event.veto();
            return;
        }

        Configs.ClassConfigImpl config = null;
        for (ExtensionMethod method : methods(Enhancement.class))
        {
            Enhancement filter = method.method().getAnnotation(Enhancement.class);
            if (Arrays.stream(filter.types()).noneMatch(t -> t == clazz || filter.withSubtypes() && t.isAssignableFrom(clazz)))
            {
                continue;
            }
            if (config == null)
            {
                config = new Configs.ClassConfigImpl(type);
            }
            if (filter.withAnnotations().length == 0 || matches((ClassInfoImpl) config.info(), filter.withAnnotations()))
            {
                enhance(method, config);
            }
        }
        if (config != null && !config.modified.isEmpty())
        {
            config.apply(event.configureAnnotatedType());
        }
    }

    private boolean matches(ClassInfoImpl type, Class<? extends Annotation>[] filter)
    {
        Set<Class<? extends Annotation>> used = new HashSet<>();
        type.metadata.values().stream().flatMap(Collection::stream).forEach(a -> collect(a.annotationType(), used));
        return Arrays.stream(filter).anyMatch(f -> f == Annotation.class ? !used.isEmpty() : used.contains(f));
    }

    // Meta-annotations count at any depth.
    private static void collect(Class<? extends Annotation> type, Set<Class<? extends Annotation>> used)
    {
        if (used.add(type))
        {
            for (Annotation meta : type.getAnnotations())
            {
                collect(meta.annotationType(), used);
            }
        }
    }

    private void enhance(ExtensionMethod method, ClassConfig config)
    {
        Class<?> element = method.element();
        if (element == ClassConfig.class || element == ClassInfo.class)
        {
            method.invoke(messages, element == ClassConfig.class ? config : config.info());
        }
        else if (element == FieldConfig.class || element == FieldInfo.class)
        {
            config.fields().forEach(field -> method.invoke(messages, element == FieldConfig.class ? field : field.info()));
        }
        else
        {
            config.constructors().forEach(ctor -> method.invoke(messages, element == MethodConfig.class ? ctor : ctor.info()));
            config.methods().forEach(m -> method.invoke(messages, element == MethodConfig.class ? m : m.info()));
        }
    }

    void registerBean(@Observes ProcessBean<?> event, BeanManager manager)
    {
        Bean<?> bean = event.getBean();
        BeanInfoImpl info = null;
        for (ExtensionMethod method : methods(Registration.class))
        {
            if (method.element() == ObserverInfo.class || (method.element() == InterceptorInfo.class && !(bean instanceof Interceptor<?>)))
            {
                continue;
            }
            List<Class<?>> expected = Arrays.asList(method.method().getAnnotation(Registration.class).types());
            if (bean.getTypes().stream().map(ClassUtil::getClazz).anyMatch(expected::contains))
            {
                if (info == null)
                {
                    info = BeanInfoImpl.of(event, manager);
                }
                method.invoke(messages, info, invokers);
            }
        }
    }

    void registerObserver(@Observes ProcessObserverMethod<?, ?> event, BeanManager manager)
    {
        for (ExtensionMethod method : methods(Registration.class))
        {
            if (method.element() == ObserverInfo.class)
            {
                Class<?> type = ClassUtil.getClazz(event.getObserverMethod().getObservedType());
                if (Arrays.stream(method.method().getAnnotation(Registration.class).types()).anyMatch(t -> t.isAssignableFrom(type)))
                {
                    method.invoke(messages, new ObserverInfoImpl(event, manager), invokers);
                }
            }
        }
    }

    void synthesize(@Observes AfterBeanDiscovery event, BeanManager manager)
    {
        contexts.forEach(context -> event.addContext(instantiate(context)));
        for (ExtensionMethod method : methods(Synthesis.class))
        {
            SyntheticComponentsImpl components = new SyntheticComponentsImpl(event, manager, method.extension().getClass());
            method.invoke(messages, components);
            components.complete();
        }
    }

    void validate(@Observes AfterDeploymentValidation event)
    {
        methods(Validation.class).forEach(method -> method.invoke(messages));
        messages.report(event);
        phases.clear();
        contexts.clear();
        excluded = null;
    }

    /** Reject at deployment what {@link #instantiate(Class)} cannot create at runtime. */
    static <T> Class<T> instantiable(Class<T> clazz)
    {
        try
        {
            int modifiers = clazz.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isAbstract(modifiers) || !clazz.getConstructor().canAccess(null))
            {
                throw new DeploymentException("Not a public class with a public zero-parameter constructor: " + clazz.getName());
            }
            return clazz;
        }
        catch (NoSuchMethodException e)
        {
            throw new DeploymentException("Missing public zero-parameter constructor: " + clazz.getName(), e);
        }
    }

    static <T> T instantiate(Class<? extends T> clazz)
    {
        try
        {
            return clazz.getConstructor().newInstance();
        }
        catch (ReflectiveOperationException e)
        {
            throw new DeploymentException("Cannot instantiate " + clazz.getName(), e);
        }
    }
}
