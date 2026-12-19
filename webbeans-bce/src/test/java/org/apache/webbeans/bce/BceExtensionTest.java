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

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

public class BceExtensionTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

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
            assertEquals(List.of(directory), DiscoveryServices.implicitExtensionArchives(loader, Set.of(directory)));
            URL descriptor = Files.createFile(webInf.resolve("beans.xml")).toUri().toURL();
            assertEquals(List.of(library), DiscoveryServices.implicitExtensionArchives(loader, Set.of(directory, descriptor, library)));
        }
    }
}
