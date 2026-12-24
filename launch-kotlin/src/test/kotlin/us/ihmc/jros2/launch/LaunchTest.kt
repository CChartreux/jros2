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
package us.ihmc.jros2.launch

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Uses shell scripts in place of ROS 2 nodes, so ROS 2 is not needed. */
@DisabledOnOs(OS.WINDOWS)
@Timeout(30)
class LaunchTest {
   @TempDir
   lateinit var directory: Path

   private val outputFile get() = directory.resolve("output.txt")

   private fun output(): List<String> = if (Files.exists(outputFile)) Files.readAllLines(outputFile) else emptyList()

   /** Appends the text to the output file. */
   private fun write(vararg text: Any, condition: Condition? = null) =
      ExecuteProcess(listOf("sh", "-c", "echo \"$1\" >> '$outputFile'", "sh", text.asList()), condition = condition)

   private fun run(vararg entities: LaunchDescriptionEntity, args: Array<String> = emptyArray()): Int =
      LaunchService(args).apply { include_launch_description(LaunchDescription(*entities)) }.run()

   /** A package in a fake ROS 2 workspace. Its executable writes its arguments, and the content of parameter files. */
   private fun fakePackage(): Action {
      val prefix = directory.resolve("install")
      Files.createDirectories(prefix.resolve("share/ament_index/resource_index/packages"))
      Files.writeString(prefix.resolve("share/ament_index/resource_index/packages/demo"), "")
      val executable = Files.createDirectories(prefix.resolve("lib/demo")).resolve("talker")
      Files.writeString(executable, "#!/bin/sh\nfor a in \"$@\"; do case \"\$a\" in *launch_params_*) cat \"\$a\";; *) echo \"\$a\";; esac; done >> '$outputFile'\n")
      executable.toFile().setExecutable(true)
      return SetEnvironmentVariable("AMENT_PREFIX_PATH", prefix)
   }

   @Test
   fun nodeGetsRosArguments() {
      val parameterFile = Files.writeString(directory.resolve("params.yaml"), "")
      assertEquals(0, run(
         fakePackage(),
         DeclareLaunchArgument("speed", default_value = "1.0"),
         DeclareLaunchArgument("robot", default_value = "go2"),
         GroupAction(listOf(
            PushRosNamespace("fleet"),
            Node(`package` = "demo", executable = "talker", name = "my_talker", namespace = LaunchConfiguration("robot"),
                 parameters = listOf(parameterFile, mapOf(
                    "speed" to LaunchConfiguration("speed"),
                    "fixed" to ParameterValue(LaunchConfiguration("speed"), value_type = Double::class),
                    "text" to ParameterValue(LaunchConfiguration("speed"), value_type = String::class),
                    "robot" to LaunchConfiguration("robot"),
                    "joined" to listOf("/", LaunchConfiguration("robot")),
                    "string" to "2",
                    "quoted" to "a \"b\" \\ \n",
                    "list" to listOf(1.0, 2.5),
                    "nested" to mapOf("on" to true, "count" to 3)
                 )),
                 remappings = listOf("chatter" to "/chatter"), arguments = listOf("--verbose"))
         )),
         args = arrayOf("speed:=2")
      ))
      assertEquals("""
         --verbose
         --ros-args
         -r
         __node:=my_talker
         -r
         __ns:=/fleet/go2
         --params-file
         $parameterFile
         --params-file
         /**:
           ros__parameters:
             "speed": 2
             "fixed": 2.0
             "text": "2"
             "robot": "go2"
             "joined": "/go2"
             "string": "2"
             "quoted": "a \"b\" \\ \n"
             "list": [1.0, 2.5]
             "nested.on": true
             "nested.count": 3
         -r
         chatter:=/chatter
      """.trimIndent(), output().joinToString("\n"))
   }

   @Test
   fun mistakesAreReported() {
      assertEquals(1, run(fakePackage(), Node(`package` = "missing", executable = "talker")))
      assertEquals(1, run(fakePackage(), Node(`package` = "demo", executable = "missing")))
      assertEquals(1, run(DeclareLaunchArgument("required")))
      assertEquals(1, run(DeclareLaunchArgument("mode", choices = listOf("a", "b")), args = arrayOf("mode:=c")))
      assertEquals(1, run(ExecuteProcess(listOf("/does/not/exist"))))
      assertEquals(1, run(IncludeLaunchDescription(PythonLaunchDescriptionSource("/does/not/exist.launch.py"))))
      assertFailsWith<LaunchException> { LaunchService(arrayOf("speed=2")) }
   }

   @Test
   fun conditionsGroupsAndIncludes() {
      val included = LaunchDescription(DeclareLaunchArgument("value", default_value = "default"), write("included ", LaunchConfiguration("value")))
      assertEquals(0, run(
         DeclareLaunchArgument("sim", default_value = "true"),
         write("if", condition = IfCondition(LaunchConfiguration("sim"))),
         write("unless", condition = UnlessCondition(LaunchConfiguration("sim"))),
         GroupAction(listOf(SetLaunchConfiguration("scoped", "yes"), write("scoped ", LaunchConfiguration("scoped")))),
         write("outside ", LaunchConfiguration("scoped", default = "no")),
         IncludeLaunchDescription(included, launch_arguments = mapOf("value" to "given")),
         write(Command("echo 'from  command'"))
      ))
      assertEquals(setOf("if", "scoped yes", "outside no", "included given", "from  command"), output().filter { it.isNotEmpty() }.toSet())
   }

   @Test
   fun eventsTimersAndRespawn() {
      val first = write("first")
      assertEquals(0, run(
         RegisterEventHandler(OnProcessExit(target_action = first, on_exit = listOf(
            write("second"), TimerAction(period = 0.3, actions = listOf(write("third")))
         ))),
         first
      ))
      assertEquals(listOf("first", "second", "third"), output())

      Files.delete(outputFile)
      assertEquals(0, run(ExecuteProcess(listOf("echo again >> '$outputFile'"), shell = true, respawn = true, respawn_max_retries = 2)))
      assertEquals(listOf("again", "again", "again"), output())
   }

   @Test
   fun shutdownSendsSigintAndEscalates() {
      val interruptible = ExecuteProcess(listOf("trap 'echo interrupted >> $outputFile; exit 0' INT; echo ready >> $outputFile; while true; do sleep 0.1; done"), shell = true)
      val stubborn = ExecuteProcess(listOf("trap '' INT TERM; echo ready >> $outputFile; while true; do sleep 0.1; done"), shell = true,
                                    sigterm_timeout = 0.5, sigkill_timeout = 0.5)
      val service = LaunchService()
      service.include_launch_description(LaunchDescription(interruptible, stubborn, TimerAction(60, listOf(write("never")))))
      val stopper = thread {
         while (output().size < 2) Thread.sleep(20)
         service.shutdown("test")
      }
      val start = System.nanoTime()
      assertEquals(0, service.run())
      stopper.join()
      assertTrue(System.nanoTime() - start < 10e9)
      assertEquals(listOf("ready", "ready", "interrupted"), output())
   }

   @Test
   fun shutdownActionStopsTheRest() {
      assertEquals(0, run(
         ExecuteProcess(listOf("sleep", "60")),
         ExecuteProcess(listOf("true"), on_exit = listOf(Shutdown("done")))
      ))
   }

   @Test
   fun jvmNodeRunsAMainClass() {
      assertEquals(0, run(JvmNode("us.ihmc.jros2.launch.ArgumentWriterKt", name = "kotlin_node", arguments = listOf(outputFile))))
      assertEquals(listOf("--ros-args", "-r", "__node:=kotlin_node"), output())
   }

   @Test
   fun showArguments() {
      val text = describeArguments(LaunchDescription(GroupAction(listOf(DeclareLaunchArgument("speed", default_value = "1.0", description = "Speed in m/s")))))
      assertTrue(text.contains("'speed':") && text.contains("Speed in m/s") && text.contains("(default: '1.0')"), text)
      assertFalse(text.contains("No arguments"))
   }

   @Test
   fun splitsCommands() {
      assertEquals(listOf("a", "b c", "d'e", "", "f g"), splitCommand("a 'b c'  \"d'e\" '' f\\ g"))
      assertFailsWith<LaunchException> { splitCommand("a 'b") }
   }
}
