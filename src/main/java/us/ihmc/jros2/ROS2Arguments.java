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

import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.common.ScalarStyle;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The ROS arguments of a command line ({@code --ros-args ... [--]}), as passed by {@code ros2 run} and launch files:
 * <ul>
 *    <li>{@code -p [node:]name:=value}, {@code --param}: a parameter value</li>
 *    <li>{@code --params-file file.yaml}: a ROS 2 parameter file</li>
 *    <li>{@code -r [node:]__node:=name}, {@code --remap}: the node name ({@code __name} is the same)</li>
 *    <li>{@code -r [node:]__ns:=/namespace}: the node namespace</li>
 * </ul>
 * Parameter values replace the default value when a node declares the parameter; the last matching value wins. For remap
 * rules the first matching rule wins, as in rcl. Topic and service remap rules are not supported and logged as a warning.
 * Other arguments are ignored.
 */
final class ROS2Arguments
{
   private static final String PARAMETERS_KEY = "ros__parameters";

   private final List<ParameterOverride> parameterOverrides = new ArrayList<>();
   private final List<Remap> remaps = new ArrayList<>();

   ROS2Arguments(String... arguments)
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
         else if (rosArguments)
         {
            switch (argument)
            {
               case "-p":
               case "--param":
                  addParameter(argument, valueAfter(arguments, i++));
                  break;
               case "--params-file":
                  addParameterFile(valueAfter(arguments, i++));
                  break;
               case "-r":
               case "--remap":
                  addRemap(argument, valueAfter(arguments, i++));
                  break;
               default:
                  break;
            }
         }
      }
   }

   private static String valueAfter(String[] arguments, int index)
   {
      if (index + 1 >= arguments.length)
      {
         throw new IllegalArgumentException("Expected a value after " + arguments[index]);
      }
      return arguments[index + 1];
   }

   private static String[] splitRule(String argument, String rule)
   {
      int separator = rule.indexOf(":=");
      if (separator <= 0)
      {
         throw new IllegalArgumentException("Expected name:=value after " + argument + ", but got '" + rule + "'");
      }
      return new String[] {rule.substring(0, separator), rule.substring(separator + 2)};
   }

   private void addParameter(String argument, String rule)
   {
      String[] nameAndValue = splitRule(argument, rule);
      String name = nameAndValue[0];
      String text = nameAndValue[1];
      int colon = name.indexOf(':');
      Pattern nodePattern = nodePattern(colon < 0 ? "/**" : name.substring(0, colon));

      Object value = null;
      try
      {
         Node node = compose(text);
         if (node instanceof ScalarNode || node instanceof SequenceNode)
         {
            value = toValue(name, node);
         }
      }
      catch (YamlEngineException ignored)
      {
         // Not YAML: used as text
      }
      parameterOverrides.add(new ParameterOverride(nodePattern, name.substring(colon + 1), value == null ? new Scalar(text, false) : value));
   }

   private void addParameterFile(String file)
   {
      try
      {
         Node root = compose(new String(Files.readAllBytes(Paths.get(file)), StandardCharsets.UTF_8));
         if (root != null)
         {
            addNodes("", asMapping(root, "the top level"));
         }
      }
      catch (IOException | YamlEngineException | IllegalArgumentException e) // Includes InvalidPathException
      {
         throw new IllegalArgumentException("Cannot read parameter file '" + file + "': " + e.getMessage(), e);
      }
   }

   /** Node names may be split over several levels: {@code ns: {node: {ros__parameters: ...}}}. */
   private void addNodes(String nodeName, MappingNode mapping)
   {
      for (NodeTuple entry : mapping.getValue())
      {
         String key = key(entry);
         if (key.equals(PARAMETERS_KEY))
         {
            if (nodeName.isEmpty())
            {
               throw new IllegalArgumentException(PARAMETERS_KEY + " must be below a node name");
            }
            addParameters(nodePattern(nodeName), "", asMapping(entry.getValueNode(), PARAMETERS_KEY));
         }
         else
         {
            String childName = nodeName.isEmpty() || key.startsWith("/") ? nodeName + key : nodeName + "/" + key;
            addNodes(childName, asMapping(entry.getValueNode(), "'" + childName + "'"));
         }
      }
   }

   private void addParameters(Pattern nodePattern, String prefix, MappingNode mapping)
   {
      for (NodeTuple entry : mapping.getValue())
      {
         String name = prefix + key(entry);
         Node value = entry.getValueNode();
         if (value instanceof MappingNode)
         {
            addParameters(nodePattern, name + ".", (MappingNode) value);
         }
         else
         {
            parameterOverrides.add(new ParameterOverride(nodePattern, name, toValue(name, value)));
         }
      }
   }

   private void addRemap(String argument, String rule)
   {
      String[] fromAndTo = splitRule(argument, rule);
      String from = fromAndTo[0];
      int colon = from.indexOf(':');
      String nodeName = colon < 0 ? null : from.substring(0, colon);
      switch (from.substring(colon + 1))
      {
         case "__node":
         case "__name":
            remaps.add(new Remap(nodeName, false, fromAndTo[1]));
            break;
         case "__ns":
            remaps.add(new Remap(nodeName, true, fromAndTo[1]));
            break;
         default:
            jros2.getLogger().warning("Ignoring remap rule '" + rule + "': only __node and __ns are supported");
            break;
      }
   }

   /** @return the node name after remapping */
   String remapNodeName(String nodeName)
   {
      return remap(nodeName, false, nodeName);
   }

   /** @return the namespace after remapping, for the node with the given (already remapped) name */
   String remapNamespace(String nodeName, String namespace)
   {
      return remap(nodeName, true, namespace);
   }

   private String remap(String nodeName, boolean namespace, String original)
   {
      for (Remap remap : remaps)
      {
         if (remap.namespace == namespace && (remap.nodeName == null || remap.nodeName.equals(nodeName)))
         {
            return remap.replacement;
         }
      }
      return original;
   }

   /**
    * @return the parameter with its overriding value, converted to the type of the default value, or the given parameter if
    *         it has no override
    * @throws IllegalArgumentException if the value cannot be converted
    */
   ROS2Parameter applyOverride(String fullyQualifiedNodeName, ROS2Parameter defaultParameter)
   {
      String name = defaultParameter.getName();
      for (int i = parameterOverrides.size() - 1; i >= 0; --i)
      {
         ParameterOverride override = parameterOverrides.get(i);
         if (override.name.equals(name) && override.nodePattern.matcher(fullyQualifiedNodeName).matches())
         {
            try
            {
               return ROS2Parameter.of(name, convert(override.value, defaultParameter.getType()));
            }
            catch (IllegalArgumentException e) // Includes NumberFormatException
            {
               throw new IllegalArgumentException("Cannot use " + override.value + " from the command line for parameter '" + name + "' of type "
                                                  + defaultParameter.getType().getRosName(), e);
            }
         }
      }
      return defaultParameter;
   }

   @SuppressWarnings("unchecked")
   private static Object convert(Object value, ROS2ParameterType type)
   {
      if (value instanceof Scalar)
      {
         Scalar scalar = (Scalar) value;
         switch (type)
         {
            case NOT_SET:
               return scalar.infer();
            case STRING:
               return scalar.text;
            case INTEGER:
               return Long.parseLong(scalar.text);
            case DOUBLE:
               return scalar.toDouble();
            case BOOL:
               return scalar.toBoolean();
            default:
               throw new IllegalArgumentException("Expected a list");
         }
      }

      List<Scalar> list = (List<Scalar>) value;
      switch (type)
      {
         case NOT_SET:
         {
            List<Object> values = new ArrayList<>();
            for (Scalar scalar : list)
               values.add(scalar.infer());
            return values;
         }
         case STRING_ARRAY:
         {
            String[] values = new String[list.size()];
            for (int i = 0; i < values.length; ++i)
               values[i] = list.get(i).text;
            return values;
         }
         case INTEGER_ARRAY:
         {
            long[] values = new long[list.size()];
            for (int i = 0; i < values.length; ++i)
               values[i] = Long.parseLong(list.get(i).text);
            return values;
         }
         case DOUBLE_ARRAY:
         {
            double[] values = new double[list.size()];
            for (int i = 0; i < values.length; ++i)
               values[i] = list.get(i).toDouble();
            return values;
         }
         case BOOL_ARRAY:
         {
            boolean[] values = new boolean[list.size()];
            for (int i = 0; i < values.length; ++i)
               values[i] = list.get(i).toBoolean();
            return values;
         }
         default:
            throw new IllegalArgumentException("Unexpected list");
      }
   }

   private static Node compose(String yaml)
   {
      return new Compose(LoadSettings.builder().build()).composeString(yaml).orElse(null);
   }

   private static MappingNode asMapping(Node node, String description)
   {
      if (!(node instanceof MappingNode))
      {
         throw new IllegalArgumentException("Expected a mapping at " + description);
      }
      return (MappingNode) node;
   }

   private static String key(NodeTuple entry)
   {
      if (!(entry.getKeyNode() instanceof ScalarNode))
      {
         throw new IllegalArgumentException("Keys must be plain names");
      }
      return ((ScalarNode) entry.getKeyNode()).getValue();
   }

   /** @return a {@link Scalar} or a list of them */
   private static Object toValue(String name, Node node)
   {
      if (node instanceof ScalarNode)
      {
         return toScalar((ScalarNode) node);
      }
      List<Scalar> list = new ArrayList<>();
      for (Node element : ((SequenceNode) node).getValue())
      {
         if (!(element instanceof ScalarNode))
         {
            throw new IllegalArgumentException("Parameter '" + name + "' may only be a value or a list of values");
         }
         list.add(toScalar((ScalarNode) element));
      }
      return list;
   }

   private static Scalar toScalar(ScalarNode node)
   {
      return new Scalar(node.getValue(), node.getScalarStyle() != ScalarStyle.PLAIN);
   }

   /** {@code *} stands for one name and {@code **} for any number of names. A name without a leading slash is in the root namespace. */
   private static Pattern nodePattern(String nodeName)
   {
      StringBuilder regex = new StringBuilder();
      for (String token : (nodeName.startsWith("/") ? nodeName.substring(1) : nodeName).split("/"))
      {
         if (token.equals("**"))
            regex.append("(/[^/]+)*");
         else if (token.equals("*"))
            regex.append("/[^/]+");
         else
            regex.append('/').append(Pattern.quote(token));
      }
      return Pattern.compile(regex.toString());
   }

   private static final class ParameterOverride
   {
      private final Pattern nodePattern;
      private final String name;
      private final Object value;

      private ParameterOverride(Pattern nodePattern, String name, Object value)
      {
         this.nodePattern = nodePattern;
         this.name = name;
         this.value = value;
      }
   }

   private static final class Remap
   {
      private final String nodeName; // null for every node
      private final boolean namespace;
      private final String replacement;

      private Remap(String nodeName, boolean namespace, String replacement)
      {
         this.nodeName = nodeName;
         this.namespace = namespace;
         this.replacement = replacement;
      }
   }

   private static final class Scalar
   {
      private final String text;
      private final boolean quoted;

      private Scalar(String text, boolean quoted)
      {
         this.text = text;
         this.quoted = quoted;
      }

      private boolean toBoolean()
      {
         switch (text.toLowerCase(Locale.ROOT))
         {
            case "true":
            case "yes":
            case "on":
               return true;
            case "false":
            case "no":
            case "off":
               return false;
            default:
               throw new IllegalArgumentException("Not a bool: " + text);
         }
      }

      private double toDouble()
      {
         switch (text.toLowerCase(Locale.ROOT))
         {
            case ".inf":
            case "+.inf":
               return Double.POSITIVE_INFINITY;
            case "-.inf":
               return Double.NEGATIVE_INFINITY;
            case ".nan":
               return Double.NaN;
            default:
               return Double.parseDouble(text);
         }
      }

      /** Used when the parameter is declared without a default value, so that its type is not known. */
      private Object infer()
      {
         if (quoted)
         {
            return text;
         }
         try
         {
            return toBoolean();
         }
         catch (IllegalArgumentException ignored)
         {
            // Not a bool
         }
         try
         {
            return Long.parseLong(text);
         }
         catch (NumberFormatException ignored)
         {
            // Not an integer
         }
         try
         {
            return toDouble();
         }
         catch (NumberFormatException ignored)
         {
            return text;
         }
      }

      @Override
      public String toString()
      {
         return "'" + text + "'";
      }
   }
}
