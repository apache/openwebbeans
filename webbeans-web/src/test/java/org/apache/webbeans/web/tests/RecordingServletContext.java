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
package org.apache.webbeans.web.tests;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;

import org.apache.webbeans.web.lifecycle.test.MockServletContext;

/** Servlet context with instance-based dynamic filter registration for listener tests. */
public class RecordingServletContext extends MockServletContext
{
    private final Map<String, RecordingFilterRegistration> filters = new LinkedHashMap<>();
    private int filterRegistrationAttempts;

    @Override
    public FilterRegistration.Dynamic addFilter(final String name, final Filter filter)
    {
        filterRegistrationAttempts++;
        if (filters.containsKey(name))
        {
            return null;
        }
        final RecordingFilterRegistration registration = new RecordingFilterRegistration(name, filter);
        filters.put(name, registration);
        return registration;
    }

    @Override
    public RecordingFilterRegistration getFilterRegistration(final String name)
    {
        return filters.get(name);
    }

    @Override
    public Map<String, ? extends FilterRegistration> getFilterRegistrations()
    {
        return Collections.unmodifiableMap(filters);
    }

    public int getFilterRegistrationAttempts()
    {
        return filterRegistrationAttempts;
    }

    public static class RecordingFilterRegistration implements FilterRegistration.Dynamic
    {
        private final String name;
        private final Filter filter;
        private final Map<String, String> initParameters = new LinkedHashMap<>();
        private final List<String> urlPatterns = new ArrayList<>();
        private final List<String> servletNames = new ArrayList<>();
        private EnumSet<DispatcherType> dispatcherTypes;
        private boolean asyncSupported;
        private boolean matchAfter;
        private int urlMappingCalls;

        private RecordingFilterRegistration(final String name, final Filter filter)
        {
            this.name = name;
            this.filter = filter;
        }

        public Filter getFilter()
        {
            return filter;
        }

        public boolean isAsyncSupported()
        {
            return asyncSupported;
        }

        public boolean isMatchAfter()
        {
            return matchAfter;
        }

        public EnumSet<DispatcherType> getDispatcherTypes()
        {
            return dispatcherTypes.clone();
        }

        public int getUrlMappingCalls()
        {
            return urlMappingCalls;
        }

        @Override
        public void setAsyncSupported(final boolean supported)
        {
            asyncSupported = supported;
        }

        @Override
        public void addMappingForUrlPatterns(final EnumSet<DispatcherType> types,
                                             final boolean after, final String... patterns)
        {
            dispatcherTypes = types.clone();
            matchAfter = after;
            urlPatterns.addAll(Arrays.asList(patterns));
            urlMappingCalls++;
        }

        @Override
        public Collection<String> getUrlPatternMappings()
        {
            return Collections.unmodifiableList(urlPatterns);
        }

        @Override
        public void addMappingForServletNames(final EnumSet<DispatcherType> types,
                                              final boolean after, final String... names)
        {
            servletNames.addAll(Arrays.asList(names));
        }

        @Override
        public Collection<String> getServletNameMappings()
        {
            return Collections.unmodifiableList(servletNames);
        }

        @Override
        public String getName()
        {
            return name;
        }

        @Override
        public String getClassName()
        {
            return filter.getClass().getName();
        }

        @Override
        public boolean setInitParameter(final String key, final String value)
        {
            return initParameters.putIfAbsent(key, value) == null;
        }

        @Override
        public String getInitParameter(final String key)
        {
            return initParameters.get(key);
        }

        @Override
        public Set<String> setInitParameters(final Map<String, String> parameters)
        {
            final Set<String> conflicts = new LinkedHashSet<>(parameters.keySet());
            conflicts.retainAll(initParameters.keySet());
            if (conflicts.isEmpty())
            {
                initParameters.putAll(parameters);
            }
            return conflicts;
        }

        @Override
        public Map<String, String> getInitParameters()
        {
            return Collections.unmodifiableMap(initParameters);
        }
    }
}
