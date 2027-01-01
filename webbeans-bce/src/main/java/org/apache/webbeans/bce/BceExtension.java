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
import java.net.URL;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.Discovery;
import jakarta.enterprise.inject.build.compatible.spi.Enhancement;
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
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessBean;
import jakarta.enterprise.inject.spi.ProcessObserverMethod;

import org.apache.webbeans.bce.model.Configs.ClassConfigImpl;
import org.apache.webbeans.bce.registration.BeanInfoImpl;
import org.apache.webbeans.bce.registration.InvokerFactoryImpl;
import org.apache.webbeans.bce.registration.ObserverInfoImpl;
import org.apache.webbeans.bce.synthetic.SyntheticComponentsImpl;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.portable.events.ExtensionLoader.ExtensionArchiveProvider;
import org.apache.webbeans.util.WebBeansUtil;

/** Bridges the five build compatible extension phases to the CDI Full lifecycle. */
public class BceExtension implements Extension, ExtensionArchiveProvider
{
    private final Map<Class<? extends Annotation>, List<ExtensionMethod>> phases = new HashMap<>();
    private final List<Class<? extends AlterableContext>> contexts = new ArrayList<>();
    private final ExtensionMessages messages = new ExtensionMessages();
    private final InvokerFactoryImpl invokers = new InvokerFactoryImpl();

    @Override
    public List<URL> extensionArchives(ClassLoader loader, Set<URL> registeredArchives)
    {
        String service = "META-INF/services/" + BuildCompatibleExtension.class.getName();
        Set<String> roots = loader.resources(service).map(BceExtension::archivePath)
                .filter(path -> path.endsWith(service))
                .map(path -> archiveRoot(path.substring(0, path.length() - service.length())))
                .collect(Collectors.toSet());
        if (roots.isEmpty())
        {
            return List.of();
        }

        // Descriptor-backed archives are registered by beans.xml URL, except for merged WAR classes.
        boolean webDescriptor = registeredArchives.stream().anyMatch(url -> url.toExternalForm().endsWith("WEB-INF/beans.xml"));
        return registeredArchives.stream().filter(url -> roots.contains(archiveRoot(archivePath(url))))
                .filter(url -> !webDescriptor || !isWebClasses(url.toExternalForm())).toList();
    }

    private static String archivePath(URL url)
    {
        return "jar".equals(url.getProtocol()) ? url.getFile() : url.toExternalForm();
    }

    private static String archiveRoot(String path)
    {
        int end = path.length();
        while (end > 0 && "/!\\".indexOf(path.charAt(end - 1)) >= 0)
        {
            end--;
        }
        return path.substring(0, end);
    }

    private static boolean isWebClasses(String location)
    {
        return location.contains("WEB-INF/classes/") || location.contains("target/classes/");
    }

    /**
     * The TCK (PriorityTest) expects that the enhancement and registration phases run for an application without
     * any bean. Nothing uses this bean, so extensions can change or veto it.
     */
    static class Marker
    {
    }

    private List<ExtensionMethod> methods(Class<? extends Annotation> phase)
    {
        return phases.getOrDefault(phase, List.of());
    }

    void discover(@Observes BeforeBeanDiscovery event, BeanManager manager)
    {
        ClassLoader loader = WebBeansUtil.getCurrentClassLoader();
        WebBeansContext.currentInstance().getLoaderService().providers(BuildCompatibleExtension.class, loader)
                .filter(provider -> !shouldSkip(provider.type(), manager))
                .forEach(provider -> ExtensionMethod.collect(provider.get(), phases));
        phases.values().forEach(methods -> methods.sort(Comparator.comparingInt(ExtensionMethod::priority)));

        if (phases.isEmpty())
        {
            return;
        }

        event.addAnnotatedType(Marker.class, Marker.class.getName()).add(Dependent.Literal.INSTANCE);
        DiscoveryServices services = new DiscoveryServices(event, manager, contexts);
        methods(Discovery.class).forEach(method -> method.invoke(messages, services));
        services.register();
    }

    void enhance(@Observes ProcessAnnotatedType<?> event)
    {
        AnnotatedType<?> type = event.getAnnotatedType();
        Class<?> clazz = type.getJavaClass();
        if (shouldVeto(clazz))
        {
            event.veto();
            return;
        }

        ClassConfigImpl config = null;
        for (ExtensionMethod callback : methods(Enhancement.class))
        {
            if (!callback.matches(clazz))
            {
                continue;
            }
            if (config == null)
            {
                config = new ClassConfigImpl(type);
            }
            callback.enhance(messages, config);
        }
        if (config != null && config.isModified())
        {
            config.apply(event.configureAnnotatedType());
        }
    }

    void registerBean(@Observes ProcessBean<?> event, BeanManager manager)
    {
        Bean<?> bean = event.getBean();
        BeanInfoImpl info = null;
        for (ExtensionMethod method : methods(Registration.class))
        {
            if (!method.matches(bean))
            {
                continue;
            }
            if (info == null)
            {
                info = BeanInfoImpl.of(event, manager);
            }
            method.invoke(messages, info, invokers);
        }
    }

    void registerObserver(@Observes ProcessObserverMethod<?, ?> event, BeanManager manager)
    {
        for (ExtensionMethod method : methods(Registration.class))
        {
            if (method.matches(event.getObserverMethod()))
            {
                method.invoke(messages, new ObserverInfoImpl(event, manager), invokers);
            }
        }
    }

    void synthesize(@Observes AfterBeanDiscovery event, BeanManager manager)
    {
        contexts.forEach(context -> event.addContext(SyntheticComponentsImpl.instantiate(context)));
        if (methods(Synthesis.class).isEmpty())
        {
            return;
        }
        var disposers = SyntheticComponentsImpl.registerLookup(event);
        for (ExtensionMethod method : methods(Synthesis.class))
        {
            SyntheticComponentsImpl components = new SyntheticComponentsImpl(event, manager, method.extension().getClass(),
                    method.method(), disposers);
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
    }

    private boolean shouldSkip(Class<?> extension, BeanManager manager)
    {
        SkipIfPortableExtensionPresent skip = extension.getAnnotation(SkipIfPortableExtensionPresent.class);
        if (skip == null)
        {
            return false;
        }
        try
        {
            manager.getExtension(skip.value());
            return true;
        }
        catch (IllegalArgumentException | TypeNotPresentException absent)
        {
            // A portable extension on the class path need not be registered in this deployment.
            return false;
        }
    }

    private boolean shouldVeto(Class<?> type)
    {
        return BuildCompatibleExtension.class.isAssignableFrom(type)
                || SyntheticBeanCreator.class.isAssignableFrom(type)
                || SyntheticBeanDisposer.class.isAssignableFrom(type)
                || SyntheticObserver.class.isAssignableFrom(type)
                || contexts.contains(type);
    }
}
