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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.enterprise.context.NormalScope;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.MetaAnnotations;
import jakarta.enterprise.inject.build.compatible.spi.ScannedClasses;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.inject.Scope;

import org.apache.webbeans.bce.model.Configs.ClassConfigImpl;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.spi.BdaScannerService;
import org.apache.webbeans.spi.BeanArchiveService;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.WebBeansUtil;

final class DiscoveryServices implements MetaAnnotations, ScannedClasses
{
    private final BeforeBeanDiscovery event;
    private final BeanManager manager;
    private final List<Class<? extends AlterableContext>> contexts;
    private final List<Runnable> registrations = new ArrayList<>();

    DiscoveryServices(BeforeBeanDiscovery event, BeanManager manager, List<Class<? extends AlterableContext>> contexts)
    {
        this.event = event;
        this.manager = manager;
        this.contexts = contexts;
    }

    void register()
    {
        registrations.forEach(Runnable::run);
    }

    @Override
    public void add(String className)
    {
        Class<?> clazz = ClassUtil.getClassFromName(className, WebBeansUtil.getCurrentClassLoader(), false);
        if (clazz == null)
        {
            throw new DeploymentException("Cannot find additional bean class " + className);
        }
        event.addAnnotatedType(manager.createAnnotatedType(clazz), BceExtension.class.getName() + ":" + className);
    }

    @Override
    public ClassConfig addQualifier(Class<? extends Annotation> type)
    {
        return configure(event.configureQualifier(type));
    }

    @Override
    public ClassConfig addInterceptorBinding(Class<? extends Annotation> type)
    {
        return configure(event.configureInterceptorBinding(type));
    }

    private ClassConfig configure(AnnotatedTypeConfigurator<?> target)
    {
        ClassConfigImpl config = new ClassConfigImpl(target.getAnnotated());
        registrations.add(() -> config.apply(target));
        return config;
    }

    @Override
    public ClassConfig addStereotype(Class<? extends Annotation> type)
    {
        ClassConfigImpl config = new ClassConfigImpl(manager.createAnnotatedType(type));
        config.addAnnotation(Stereotype.class);
        registrations.add(() -> event.addStereotype(type, config.info().javaAnnotations().toArray(Annotation[]::new)));
        return config;
    }

    @Override
    public void addContext(Class<? extends Annotation> scope, Class<? extends AlterableContext> context)
    {
        if (!scope.isAnnotationPresent(NormalScope.class) && !scope.isAnnotationPresent(Scope.class))
        {
            throw new IllegalArgumentException("Not a scope: " + scope);
        }
        contexts.add(context);
    }

    @Override
    public void addContext(Class<? extends Annotation> scope, boolean normal, Class<? extends AlterableContext> context)
    {
        event.addScope(scope, normal, false);
        contexts.add(context);
    }

    // CDI 4.1 section 24.1. An extension archive without beans.xml is not an implicit bean archive.
    // OWB identifies explicit archives by their descriptor URL and implicit ones by the archive root.
    static Set<Class<?>> extensionArchiveClasses()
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
}
