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

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.Messages;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.lang.model.AnnotationTarget;

import org.apache.webbeans.logger.WebBeansLoggerFacade;

final class ExtensionMessages implements Messages
{
    private static final Logger LOGGER = WebBeansLoggerFacade.getLogger(BceExtension.class);
    private final List<Exception> problems = new ArrayList<>();

    void report(AfterDeploymentValidation event)
    {
        problems.forEach(event::addDeploymentProblem);
        problems.clear();
    }

    @Override
    public void error(Exception exception)
    {
        // Every error is a deployment problem, but the container rethrows a DefinitionException as it is.
        problems.add(exception instanceof DefinitionException ? new DeploymentException(exception) : exception);
        // Deployment can abort before AfterDeploymentValidation.
        LOGGER.log(Level.SEVERE, exception.getMessage(), exception);
    }

    @Override
    public void info(String message)
    {
        LOGGER.info(message);
    }

    @Override
    public void info(String message, AnnotationTarget relatedTo)
    {
        info(message + " [" + relatedTo + "]");
    }

    @Override
    public void info(String message, BeanInfo relatedTo)
    {
        info(message + " [" + relatedTo + "]");
    }

    @Override
    public void info(String message, ObserverInfo relatedTo)
    {
        info(message + " [" + relatedTo + "]");
    }

    @Override
    public void warn(String message)
    {
        LOGGER.warning(message);
    }

    @Override
    public void warn(String message, AnnotationTarget relatedTo)
    {
        warn(message + " [" + relatedTo + "]");
    }

    @Override
    public void warn(String message, BeanInfo relatedTo)
    {
        warn(message + " [" + relatedTo + "]");
    }

    @Override
    public void warn(String message, ObserverInfo relatedTo)
    {
        warn(message + " [" + relatedTo + "]");
    }

    @Override
    public void error(String message)
    {
        error(new DeploymentException(message));
    }

    @Override
    public void error(String message, AnnotationTarget relatedTo)
    {
        error(message + " [" + relatedTo + "]");
    }

    @Override
    public void error(String message, BeanInfo relatedTo)
    {
        error(message + " [" + relatedTo + "]");
    }

    @Override
    public void error(String message, ObserverInfo relatedTo)
    {
        error(message + " [" + relatedTo + "]");
    }
}
