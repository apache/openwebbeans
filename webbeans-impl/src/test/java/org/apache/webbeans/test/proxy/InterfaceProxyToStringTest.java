/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.test.proxy;

import java.util.HashMap;
import java.util.Map;

import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Named;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * OWB-1475: a client proxy of an interface must forward {@code toString()} to the contextual instance.
 */
public class InterfaceProxyToStringTest extends AbstractUnitTest
{
    @Test
    public void toStringIsForwardedToTheContextualInstance()
    {
        startContainer(MapProducer.class);

        final Map<String, String> map = getInstance("map");
        assertNotEquals(HashMap.class, map.getClass());
        assertEquals("{}", map.toString());

        map.put("key", "value");
        assertEquals("{key=value}", map.toString());
    }

    @Test
    public void toStringIsForwardedForAnInterfaceWithoutMethods()
    {
        startContainer(MarkerProducer.class);

        final Marker marker = getInstance("marker");
        assertNotEquals(MarkerImpl.class, marker.getClass());
        assertEquals("the marker", marker.toString());
    }

    public interface Marker
    {
    }

    public static class MarkerImpl implements Marker
    {
        @Override
        public String toString()
        {
            return "the marker";
        }
    }

    public static class MarkerProducer
    {
        @Produces
        @RequestScoped
        @Named("marker")
        public Marker marker()
        {
            return new MarkerImpl();
        }
    }

    public static class MapProducer
    {
        @Produces
        @RequestScoped
        @Named("map")
        public Map<String, String> map()
        {
            return new HashMap<>();
        }
    }
}
