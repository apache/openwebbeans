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
package org.apache.webbeans.jsf.test;

import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.config.WebBeansFinder;
import org.apache.webbeans.container.BeanManagerImpl;
import org.apache.webbeans.jsf.OwbApplication;
import org.apache.webbeans.jsf.OwbApplicationFactory;

import jakarta.faces.application.Application;
import jakarta.faces.application.ApplicationFactory;
import jakarta.faces.application.ApplicationWrapper;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class OwbApplicationFactoryTest
{
    private ClassLoader originalClassLoader;
    private ClassLoader applicationClassLoader;
    private Application facesApplication;
    private ApplicationFactory facesFactory;
    private ApplicationFactory factory;

    @Before
    public void setUp()
    {
        // the WebBeansContext is bound to the context class loader, so each test gets a new one
        originalClassLoader = Thread.currentThread().getContextClassLoader();
        applicationClassLoader = new ClassLoader(originalClassLoader)
        {
        };
        Thread.currentThread().setContextClassLoader(applicationClassLoader);

        facesApplication = new TestApplication(null);
        facesFactory = new TestApplicationFactory(facesApplication);
        factory = new OwbApplicationFactory(facesFactory);
    }

    @After
    public void tearDown()
    {
        WebBeansFinder.clearInstances(applicationClassLoader);
        Thread.currentThread().setContextClassLoader(originalClassLoader);
    }

    @Test
    public void getWrapsFacesApplicationWhenInUse()
    {
        useBeanManager();

        assertOwbApplicationAround(facesApplication, factory.getApplication());
        Assert.assertSame(factory.getApplication(), factory.getApplication());
    }

    @Test
    public void setAndRestoreWhenInUse()
    {
        useBeanManager();
        Application original = factory.getApplication();
        Application application = new TestApplication(original);

        factory.setApplication(application);
        Assert.assertSame(application, factory.getApplication());
        Assert.assertSame(application, facesFactory.getApplication());

        factory.setApplication(original);
        Assert.assertSame(original, factory.getApplication());
        Assert.assertSame(original, facesFactory.getApplication());
    }

    @Test
    public void setBeforeAnyGetWhenInUse()
    {
        useBeanManager();
        Application application = new TestApplication(facesApplication);

        factory.setApplication(application);
        Assert.assertSame(application, factory.getApplication());
    }

    @Test
    public void rejectedApplicationKeepsCurrentOneWhenInUse()
    {
        useBeanManager();
        Application application = new TestApplication(factory.getApplication());
        factory.setApplication(application);

        Assert.assertThrows(NullPointerException.class, () -> factory.setApplication(null));
        Assert.assertSame(application, factory.getApplication());
    }

    @Test
    public void setAndRestoreWhenNotInUse()
    {
        Assert.assertSame(facesApplication, factory.getApplication());
        Application application = new TestApplication(facesApplication);

        factory.setApplication(application);
        Assert.assertSame(application, factory.getApplication());

        factory.setApplication(facesApplication);
        Assert.assertSame(facesApplication, factory.getApplication());
    }

    @Test
    public void applicationSetBeforeInUseGetsWrapped()
    {
        Application application = new TestApplication(factory.getApplication());
        factory.setApplication(application);

        useBeanManager();
        assertOwbApplicationAround(application, factory.getApplication());
    }

    private void useBeanManager()
    {
        WebBeansContext webBeansContext = WebBeansContext.currentInstance();
        BeanManagerImpl beanManager = webBeansContext.getBeanManagerImpl();
        Assert.assertFalse(beanManager.isInUse());
        beanManager.addBean(webBeansContext.getBeanManagerBean());
        Assert.assertTrue(beanManager.isInUse());
    }

    private void assertOwbApplicationAround(Application expected, Application actual)
    {
        Assert.assertTrue(actual instanceof OwbApplication);
        Assert.assertSame(expected, ((OwbApplication) actual).getWrapped());
    }

    private static class TestApplication extends ApplicationWrapper
    {
        private TestApplication(Application delegate)
        {
            super(delegate);
        }
    }

    /**
     * Keeps the application like the factory of the Faces implementation does.
     */
    private static class TestApplicationFactory extends ApplicationFactory
    {
        private Application application;

        private TestApplicationFactory(Application application)
        {
            this.application = application;
        }

        @Override
        public Application getApplication()
        {
            return application;
        }

        @Override
        public void setApplication(Application application)
        {
            if (application == null)
            {
                throw new NullPointerException("application");
            }
            this.application = application;
        }
    }
}
