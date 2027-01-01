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

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;
import java.util.stream.Stream;

import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.SkipIfPortableExtensionPresent;
import jakarta.enterprise.inject.se.SeContainerInitializer;

import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.logger.WebBeansLoggerFacade;
import org.apache.webbeans.service.DefaultLoaderService;
import org.apache.webbeans.spi.LoaderService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class BceExtensionTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void logsErrorsBeforeDeploymentValidation()
    {
        Logger logger = WebBeansLoggerFacade.getLogger(BceExtension.class);
        List<LogRecord> records = new ArrayList<>();
        StreamHandler handler = new StreamHandler()
        {
            @Override
            public void publish(LogRecord record)
            {
                records.add(record);
            }
        };
        logger.addHandler(handler);
        try
        {
            Exception failure = new IllegalStateException("Cannot configure extension");
            new ExtensionMessages().error(failure);
            assertEquals(1, records.size());
            assertEquals(Level.SEVERE, records.get(0).getLevel());
            assertSame(failure, records.get(0).getThrown());
        }
        finally
        {
            logger.removeHandler(handler);
        }
    }

    @Test
    public void customLoaderCanSupplyProvidersWithoutInstantiatingSkippedExtensions()
    {
        List<Class<?>> inspected = new ArrayList<>();
        LoaderService loader = new DefaultLoaderService()
        {
            @Override
            public <T> Stream<ServiceLoader.Provider<T>> providers(Class<T> serviceType, ClassLoader classLoader)
            {
                return Stream.of(new ServiceLoader.Provider<T>()
                {
                    @Override
                    public Class<? extends T> type()
                    {
                        inspected.add(serviceType);
                        return Skipped.class.asSubclass(serviceType);
                    }

                    @Override
                    public T get()
                    {
                        throw new AssertionError("Skipped extension was instantiated");
                    }
                });
            }
        };
        try (var container = SeContainerInitializer.newInstance().disableDiscovery()
                .addProperty(LoaderService.class.getName(), loader).initialize())
        {
            assertEquals(List.of(BuildCompatibleExtension.class), inspected);
        }
    }

    @SkipIfPortableExtensionPresent(BceExtension.class)
    public static class Skipped implements BuildCompatibleExtension
    {
    }

    @Test
    public void extensionArchiveRoots() throws Exception
    {
        String service = "META-INF/services/" + BuildCompatibleExtension.class.getName();
        Path webInf = temporary.newFolder("WEB-INF").toPath();
        Path classes = Files.createDirectory(webInf.resolve("classes"));
        Files.createDirectories(classes.resolve(service).getParent());
        Files.createFile(classes.resolve(service));
        Path jar = temporary.newFile("extension library.jar").toPath();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar)))
        {
            out.putNextEntry(new JarEntry(service));
        }

        URL directory = classes.toUri().toURL();
        URL library = jar.toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{directory, library}, null))
        {
            Properties properties = new Properties();
            properties.setProperty(OpenWebBeansConfiguration.SCAN_EXTENSION_JARS, "false");
            WebBeansContext context = new WebBeansContext(Map.of(), properties);
            Set<URL> archives = context.getBeanArchiveService().getRegisteredBeanArchives();
            archives.add(directory);
            archives.add(library);
            var extensions = context.getExtensionLoader();
            extensions.loadExtensionServices(loader);
            assertEquals(Set.of(), extensions.getExtensionJars());

            Properties ignored = new Properties();
            ignored.putAll(properties);
            ignored.setProperty(OpenWebBeansConfiguration.IGNORED_EXTENSIONS, BceExtension.class.getName());
            WebBeansContext other = new WebBeansContext(Map.of(), ignored);
            other.getBeanArchiveService().getRegisteredBeanArchives().addAll(archives);
            other.getExtensionLoader().addExtensions(List.of(new BceExtension()));
            other.getExtensionLoader().loadExtensionServices(loader);
            assertEquals(Set.of(), other.getExtensionLoader().getExtensionJars());

            extensions.addExtensions(List.of(new BceExtension()));
            extensions.loadExtensionServices(loader);
            assertEquals(Set.of(directory, library), extensions.getExtensionJars());

            extensions.getExtensionJars().clear();
            URL jarRoot = URI.create("jar:" + library + "!/").toURL();
            archives.remove(library);
            archives.add(jarRoot);
            URL descriptor = Files.createFile(webInf.resolve("beans.xml")).toUri().toURL();
            archives.add(descriptor);
            extensions.loadExtensionServices(loader);
            assertEquals(Set.of(jarRoot), extensions.getExtensionJars());
        }
    }
}
