/*
 *  Copyright 2026 Florida Institute for Human and Machine Cognition (IHMC)
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package us.ihmc.jros2;

import java.util.HashMap;
import java.util.Map;

/**
 * Parameter values given on the command line as {@code --ros-args -p name:=value}, which is how a launch file passes them.
 * They replace the default value when a node declares the parameter. {@code -p node:name:=value} only applies to the node
 * with that name.
 */
final class ROS2ParameterOverrides
{
   private final Map<String, String> values = new HashMap<>();

   ROS2ParameterOverrides(String... arguments)
   {
      boolean rosArguments = false;
      for (int i = 0; i < arguments.length; ++i)
      {
         String argument = arguments[i];
         if (argument.equals("--ros-args"))
         {
            rosArguments = true;
         }
         else if (argument.equals("--"))
         {
            rosArguments = false;
         }
         else if (rosArguments && (argument.equals("-p") || argument.equals("--param")))
         {
            String rule = i + 1 < arguments.length ? arguments[++i] : "";
            int separator = rule.indexOf(":=");
            if (separator <= 0)
            {
               throw new IllegalArgumentException("Expected name:=value after " + argument + ", but got '" + rule + "'");
            }
            values.put(rule.substring(0, separator), rule.substring(separator + 2));
         }
      }
   }

   /**
    * @return the parameter with its overriding value, converted to the type of the default value, or the given parameter if
    *         it has no override
    * @throws IllegalArgumentException if the value cannot be converted
    */
   ROS2Parameter apply(String nodeName, ROS2Parameter defaultParameter)
   {
      String name = defaultParameter.getName();
      String value = values.getOrDefault(nodeName + ":" + name, values.get(name));
      if (value == null)
      {
         return defaultParameter;
      }

      try
      {
         switch (defaultParameter.getType())
         {
            case NOT_SET:
            case STRING:
               return ROS2Parameter.of(name, value);
            case INTEGER:
               return ROS2Parameter.of(name, Long.parseLong(value));
            case DOUBLE:
               return ROS2Parameter.of(name, Double.parseDouble(value));
            case BOOL:
               if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false"))
               {
                  return ROS2Parameter.of(name, Boolean.parseBoolean(value));
               }
               break;
            default:
               break; // Arrays are not supported
         }
      }
      catch (NumberFormatException ignored)
      {
         // Reported below
      }
      throw new IllegalArgumentException("Cannot use '" + value + "' from the command line for parameter '" + name + "' of type "
                                         + defaultParameter.getType().getRosName());
   }
}
