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
@file:Suppress("PropertyName", "FunctionName", "ConstructorParameterNaming")

package us.ihmc.jros2.launch

import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** A mistake in a launch file or its arguments. */
class LaunchException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The state while launching. */
class LaunchContext internal constructor(
   val launch_service: LaunchService,
   val launch_configurations: MutableMap<String, String>,
   val environment: MutableMap<String, String>
) {
   /** The text of a [String], [Path], number, boolean, [Substitution], or [List] of these. */
   fun perform(value: Any?): String = when (value) {
      is String -> value
      is Substitution -> value.perform(this)
      is Path, is Number, is Boolean -> value.toString()
      is List<*> -> value.joinToString("", transform = ::perform)
      else -> throw LaunchException("expected a text, a path, a substitution or a list of them, but got: $value")
   }

   internal fun performBoolean(value: Any): Boolean = when (val text = perform(value).trim().lowercase()) {
      "true", "1" -> true
      "false", "0" -> false
      else -> throw LaunchException("expected true, false, 1 or 0, but got '$text'")
   }

   internal fun performSeconds(value: Any): Double {
      val text = perform(value)
      return text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: throw LaunchException("expected a time in seconds, but got '$text'")
   }

   internal fun copy() = LaunchContext(launch_service, launch_configurations.toMutableMap(), environment.toMutableMap())
}

/**
 * Launches a [LaunchDescription] and waits until everything in it has ended. Most launch files only need [launch].
 *
 * @param argv launch arguments as `name:=value`
 */
class LaunchService(argv: Array<String> = emptyArray()) {
   private class RunningProcess(val description: ProcessDescription, val label: String, val process: Process, val retries: Int)

   private class Handler(val handler: ProcessEventHandler, val context: LaunchContext)

   private val context = LaunchContext(this, parseArguments(argv), System.getenv().toMutableMap())
   private val descriptions = mutableListOf<LaunchDescription>()

   // Everything below is only used on the thread of the loop, except where it says otherwise
   private val loop = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "launch").apply { isDaemon = true } }
   private val running = mutableListOf<RunningProcess>()
   private val handlers = mutableListOf<Handler>()
   private val timers = mutableListOf<ScheduledFuture<*>>()
   private var processCounter = 0
   private var shuttingDown = false
   private var returnCode = 0

   private val pendingTasks = AtomicInteger() // Any thread
   private val finished = CountDownLatch(1) // Any thread
   private val logFile = createLogFile() // Any thread, synchronized

   fun include_launch_description(launch_description: LaunchDescription) {
      descriptions += launch_description
   }

   /** @return 0, or 1 if the launch file has a mistake */
   fun run(): Int {
      log("INFO", "launch", "All log files can be found below ${logFile?.first?.parent ?: "(none)"}")
      // Ctrl+C and SIGTERM
      val shutdownHook = Thread {
         shutdown("signal")
         finished.await()
      }
      Runtime.getRuntime().addShutdownHook(shutdownHook)
      post { descriptions.forEach { it.visit(context) } }
      finished.await()
      try {
         Runtime.getRuntime().removeShutdownHook(shutdownHook)
      } catch (_: IllegalStateException) {
         // Already shutting down
      }
      loop.shutdownNow()
      logFile?.second?.close()
      return returnCode
   }

   /** Stops everything. May be called from any thread. */
   fun shutdown(reason: String = "reason not given") {
      post {
         if (!shuttingDown) {
            shuttingDown = true
            log("INFO", "launch", "shutting down: $reason")
            timers.forEach { timer ->
               if (timer.cancel(false)) {
                  pendingTasks.decrementAndGet()
               }
            }
            running.toList().forEach(::stop)
         }
      }
   }

   private fun stop(running: RunningProcess) {
      signal(running, "INT", "SIGINT")
      val sigterm = running.description.sigtermTimeout
      afterSeconds(sigterm) {
         if (running.process.isAlive) {
            log("ERROR", running.label, "process[${running.label}] failed to terminate $sigterm seconds after receiving SIGINT, escalating to SIGTERM")
            signal(running, "TERM", "SIGTERM")
         }
      }
      val sigkill = running.description.sigkillTimeout
      afterSeconds(sigterm + sigkill) {
         if (running.process.isAlive) {
            log("ERROR", running.label, "process[${running.label}] failed to terminate $sigkill seconds after receiving SIGTERM, escalating to SIGKILL")
            running.process.descendants().forEach { it.destroyForcibly() }
            running.process.destroyForcibly()
         }
      }
   }

   private fun signal(running: RunningProcess, signal: String, signalName: String) {
      if (!running.process.isAlive) {
         return
      }
      log("INFO", running.label, "sending signal '$signalName' to process[${running.label}]")
      if (WINDOWS || signal == "TERM") {
         running.process.destroy()
      } else {
         // Java can only send SIGTERM and SIGKILL
         ProcessBuilder("sh", "-c", "kill -$signal ${running.process.pid()}")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
      }
   }

   internal fun register(handler: ProcessEventHandler, context: LaunchContext) {
      handlers += Handler(handler, context)
   }

   /** Counts as something to wait for, unless everything shuts down. */
   internal fun schedule(seconds: Double, task: () -> Unit) {
      if (shuttingDown) {
         return
      }
      pendingTasks.incrementAndGet()
      timers.removeIf { it.isDone }
      timers += loop.schedule({ runTask(task) }, (seconds * 1e9).toLong(), TimeUnit.NANOSECONDS)
   }

   private fun afterSeconds(seconds: Double, task: () -> Unit) {
      loop.schedule(task, (seconds * 1e9).toLong(), TimeUnit.NANOSECONDS)
   }

   private fun post(task: () -> Unit) {
      pendingTasks.incrementAndGet()
      try {
         loop.execute { runTask(task) }
      } catch (_: java.util.concurrent.RejectedExecutionException) {
         pendingTasks.decrementAndGet() // Already finished
      }
   }

   private fun runTask(task: () -> Unit) {
      try {
         task()
      } catch (e: Exception) {
         returnCode = 1
         log("ERROR", "launch", "Caught exception in launch: ${if (e is LaunchException) e.message else e.stackTraceToString()}")
         shutdown("error in launch file")
      } finally {
         if (pendingTasks.decrementAndGet() == 0 && running.isEmpty()) {
            finished.countDown()
         }
      }
   }

   internal fun start(description: ProcessDescription, retries: Int = 0) {
      if (shuttingDown) {
         return
      }
      val label = "${description.name}-${++processCounter}"
      val builder = ProcessBuilder(description.command).directory(description.directory)
      builder.environment().apply { clear(); putAll(description.environment) }
      val process = try {
         builder.start()
      } catch (e: IOException) {
         throw LaunchException("cannot start ${description.command}: ${e.message}", e)
      }
      log("INFO", label, "process started with pid [${process.pid()}]")
      val runningProcess = RunningProcess(description, label, process, retries)
      running += runningProcess

      val readers = listOf(
         readLines(process.inputStream) { print(it, label, description.screen, System.out) },
         readLines(process.errorStream) { print(it, label, true, System.err) }
      )
      thread(isDaemon = true, name = "launch-wait-$label") {
         val exitCode = process.waitFor()
         // A child of the process may keep the output open
         readers.forEach { it.join(500) }
         post { exited(runningProcess, exitCode) }
      }
      runHandlers<OnProcessStart>(description.action)
   }

   private fun exited(exited: RunningProcess, exitCode: Int) {
      val description = exited.description
      running -= exited
      val stoppedBySignal = shuttingDown && exitCode in STOPPED_EXIT_CODES
      if (exitCode == 0 || stoppedBySignal) {
         log("INFO", exited.label, "process has finished cleanly [pid ${exited.process.pid()}]")
      } else {
         log("ERROR", exited.label, "process has died [pid ${exited.process.pid()}, exit code $exitCode, cmd '${description.command.joinToString(" ")}']")
      }
      if (shuttingDown) {
         return
      }
      description.action.on_exit.forEach { it.visit(description.context) }
      runHandlers<OnProcessExit>(description.action)
      val maxRetries = description.action.respawn_max_retries
      if (description.respawn && (maxRetries < 0 || exited.retries < maxRetries)) {
         schedule(description.action.respawn_delay) { start(description, exited.retries + 1) }
      }
   }

   private inline fun <reified T : ProcessEventHandler> runHandlers(action: ExecuteLocal) {
      handlers.filter { it.handler is T && (it.handler.target_action == null || it.handler.target_action === action) }
         .forEach { registered -> registered.handler.entities.forEach { it.visit(registered.context) } }
   }

   private fun readLines(stream: InputStream, onLine: (String) -> Unit) = thread(isDaemon = true, name = "launch-output") {
      try {
         stream.bufferedReader().forEachLine(onLine)
      } catch (_: IOException) {
         // Closed
      }
   }

   private fun print(line: String, label: String, screen: Boolean, stream: java.io.PrintStream) {
      val text = "[$label] $line"
      writeToLogFile(text)
      if (screen) {
         stream.println(text)
      }
   }

   internal fun log(level: String, name: String, message: String) {
      val text = "[$level] [$name]: $message"
      writeToLogFile(text)
      println(text)
   }

   private fun writeToLogFile(text: String) {
      val (_, writer) = logFile ?: return
      synchronized(writer) {
         try {
            writer.write(text)
            writer.newLine()
            writer.flush()
         } catch (_: IOException) {
            // Closed or disk full. The launched processes matter more.
         }
      }
   }

   private fun createLogFile(): Pair<Path, java.io.BufferedWriter>? = try {
      val environment = System.getenv()
      val home = environment["ROS_HOME"]?.takeIf { it.isNotEmpty() } ?: Path.of(System.getProperty("user.home"), ".ros").toString()
      val root = environment["ROS_LOG_DIR"]?.takeIf { it.isNotEmpty() }?.let { Path.of(it) } ?: Path.of(home, "log")
      val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSSSSS"))
      val directory = Files.createDirectories(root.resolve("$time-kotlin-${ProcessHandle.current().pid()}"))
      val file = directory.resolve("launch.log")
      file to Files.newBufferedWriter(file)
   } catch (e: IOException) {
      System.err.println("[WARNING] [launch]: cannot write a log file: $e")
      null
   }

   private companion object {
      val WINDOWS = System.getProperty("os.name").startsWith("Windows")

      /** SIGINT and SIGTERM: as reported by Java for native programs and as returned by a JVM or a shell */
      val STOPPED_EXIT_CODES = setOf(130, 143)

      fun parseArguments(argv: Array<String>): MutableMap<String, String> {
         val configurations = linkedMapOf<String, String>()
         for (argument in argv) {
            val separator = argument.indexOf(":=")
            if (separator <= 0) {
               throw LaunchException("malformed launch argument '$argument', expected format '<name>:=<value>'")
            }
            configurations[argument.substring(0, separator)] = argument.substring(separator + 2)
         }
         return configurations
      }
   }
}

/**
 * Launches a description from the main function of a Kotlin launch file and ends the program when everything has ended:
 * ```
 * fun main(args: Array<String>) = launch(generate_launch_description(), args)
 * ```
 *
 * @param args `name:=value` for launch arguments, or `--show-args` (`-s`) to list them
 */
fun launch(launch_description: LaunchDescription, args: Array<String> = emptyArray()) {
   if (args.any { it == "--show-args" || it == "--show-arguments" || it == "-s" }) {
      print(describeArguments(launch_description))
      return
   }
   val returnCode = try {
      LaunchService(args).apply { include_launch_description(launch_description) }.run()
   } catch (e: LaunchException) {
      System.err.println("[ERROR] [launch]: ${e.message}")
      1
   }
   if (returnCode != 0) {
      exitProcess(returnCode)
   }
}

internal fun describeArguments(description: LaunchDescription): String {
   val arguments = linkedMapOf<String, DeclareLaunchArgument>()
   fun collect(entity: LaunchDescriptionEntity) {
      if (entity is DeclareLaunchArgument) {
         arguments.putIfAbsent(entity.name, entity)
      }
      entity.describe_sub_entities().forEach(::collect)
   }
   collect(description)

   return buildString {
      appendLine("Arguments (pass arguments as '<name>:=<value>'):")
      if (arguments.isEmpty()) {
         appendLine("\n  No arguments.")
      }
      for (argument in arguments.values) {
         appendLine("\n    '${argument.name}':")
         appendLine("        ${argument.description ?: "no description given"}" + (argument.choices?.let { " Valid choices are: $it" } ?: ""))
         when (val default = argument.default_value) {
            null -> {}
            is String, is Number, is Boolean, is Path -> appendLine("        (default: '$default')")
            else -> appendLine("        (default: computed while launching)")
         }
      }
   }
}
