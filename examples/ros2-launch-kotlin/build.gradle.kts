import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
   kotlin("jvm") version "2.2.20"
   id("application")
}

group = "us.ihmc"
version = "1.0.0"

// colcon keeps build files out of the source directory (see CMakeLists.txt)
providers.gradleProperty("colconBuildDirectory").orNull?.let { layout.buildDirectory.set(file(it)) }

repositories {
   mavenLocal()
   mavenCentral()
   maven {
      url = uri("https://robotlabfiles.ihmc.us/repository/")
      content {
         includeGroup("us.ihmc")
      }
   }
}

dependencies {
   implementation("us.ihmc:jros2:1.6.0")
   implementation("us.ihmc:jros2-launch-kotlin:1.6.0")
}

java {
   sourceCompatibility = JavaVersion.VERSION_17
   targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
   compilerOptions {
      jvmTarget.set(JvmTarget.JVM_17)
   }
}

application {
   // ./gradlew run                         (no ROS 2 needed)
   // ./gradlew run --args="rate:=5.0"
   // ./gradlew run --args="--show-args"
   applicationName = "robot_launch"
   mainClass.set("us.ihmc.RobotLaunchKt")
}

// A start script for each node, so that `ros2 run` and Node(package = ..., executable = ...) find it
val talkerScript = tasks.register<CreateStartScripts>("talkerScript") {
   applicationName = "talker"
   mainClass.set("us.ihmc.TalkerKt")
   classpath = tasks.startScripts.get().classpath
   outputDir = layout.buildDirectory.dir("talkerScript").get().asFile
}

distributions {
   main {
      distributionBaseName.set("app")
      contents {
         from(talkerScript) { into("bin") }
      }
   }
}

tasks.installDist {
   into(layout.buildDirectory.dir("install/app"))
}
