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
package org.apache.webbeans.test.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.apache.webbeans.util.SingleItemSet;
import org.junit.Test;

public class SingleItemSetTest
{
    @Test
    public void toArrayWithTypedArray()
    {
        SingleItemSet<String> set = new SingleItemSet<>("a");

        // the assignment is needed to trigger the implicit cast to String[]
        String[] empty = set.toArray(new String[0]);
        assertArrayEquals(new String[]{"a"}, empty);

        String[] exact = new String[1];
        assertSame(exact, set.toArray(exact));
        assertEquals("a", exact[0]);

        String[] larger = {"x", "y"};
        assertSame(larger, set.toArray(larger));
        assertArrayEquals(new String[]{"a", null}, larger);
    }
}
