import Dependencies.Versions
import com.typesafe.tools.mima.plugin.MimaKeys.mimaPreviousArtifacts

lazy val binaryCompatibleWith = Set("1.0.0")

lazy val requiredJdk = 25

lazy val checkedJdk: Int = {
  val running = sys.props.getOrElse("java.specification.version", "unknown")
  val major   = running.split('.').headOption.flatMap(_.toIntOption).getOrElse(0)

  if (major < requiredJdk) {
    sys.error(
      s"opensearch4s requires JDK $requiredJdk or newer; this build is running on JDK $running. " +
        "kyo ships Java 25 class files, so opensearch4s-kyo cannot be compiled by an older JDK. " +
        "Point JAVA_HOME at a JDK 25 install (`cs java --jvm 25`, or `brew install openjdk@25`) and retry."
    )
  }

  major
}

Global / onLoad := {
  val _ = checkedJdk
  (Global / onLoad).value
}

lazy val olderJdk: Option[File] = sys.env.get("OPENSEARCH4S_TEST_JAVA_HOME").map(file)

lazy val olderJdkRelease = olderJdk.fold(Int.MaxValue) { home =>
  IO.readLines(home / "release").collectFirst { case line if line.startsWith("JAVA_VERSION=") => line.split('"')(1).takeWhile(_.isDigit).toInt }.getOrElse(17)
}

lazy val tooNewForOlderJdk = Map("Kyo" -> 25, "Ox" -> 21).filter { case (_, release) => release > olderJdkRelease }.keySet

lazy val olderJdkSettings = olderJdk.toSeq.flatMap { home =>
  Seq(
    Test / fork          := true,
    Test / javaHome      := Some(home),
    Test / baseDirectory := (LocalRootProject / baseDirectory).value,
    Test / testOptions += Tests.Filter { suite =>
      !tooNewForOlderJdk.exists(runtime => suite.contains(runtime) || suite.startsWith(s"opensearch4s.runtime.${runtime.toLowerCase}."))
    },
  )
}

lazy val sourceLevel = settingKey[String]("Scala -source level the build compiles against")

lazy val checkVulnerabilities = taskKey[Unit]("ask osv.dev about every dependency the published modules bring in")

lazy val publishedDependencies = Def.task {
  val modules = update.value.configuration(ConfigRef("runtime")).toSeq.flatMap(_.modules).filterNot(_.evicted).map(_.module)
  val own     = organization.value

  if ((publish / skip).value) Nil
  else modules.filterNot(_.organization == own).map(module => Vulnerabilities.Coordinates(s"${module.organization}:${module.name}", module.revision))
}

lazy val commonSettings = olderJdkSettings ++ Seq(
  organization           := "now.sendline",
  organizationName       := "Sendline",
  organizationHomepage   := Some(uri("https://oss.sendline.now/")),
  homepage               := Some(uri("https://oss.sendline.now/opensearch4s/")),
  description            := "OpenSearch client for Scala 3: typed indexes, queries and aggregations on any runtime",
  version                := "1.1.0",
  versionScheme          := Some("semver-spec"),
  scalaVersion           := Versions.scala3,
  parallelExecution      := true,
  publishMavenStyle      := true,
  Test / publishArtifact := false,
  licenses               := List(License.Apache2),
  pomIncludeRepository   := { _ => false },
  publishTo              := localStaging.value,
  scmInfo                := Some(
    ScmInfo(
      uri("https://github.com/sendline-now/opensearch4s"),
      "git@github.com:sendline-now/opensearch4s.git",
    )
  ),
  developers             := List(
    Developer(
      "shadowsmind",
      "Alexandr Oshlakov",
      "shadowsmind.dev@gmail.com",
      uri("https://github.com/shadowsmind"),
    )
  ),
  libraryDependencies ++= Dependencies.Testing.all,
  exportJars             := false,
  sourceLevel            := "3.9",
  scalacOptions ++= Seq(
    "-encoding",
    "UTF-8",
    "-java-output-version",
    "17",
    s"-source:${sourceLevel.value}",
    "-deprecation",
    "-feature",
    "-unchecked",
    "-Xcheck-macros",
    "-Wunused:all",
    "-Wvalue-discard",
    "-WunstableInlineAccessors",
    "-Wshadow:all",
    "-Winfer-union",
    "-Wimplausible-patterns",
    "-Wrecurse-with-default",
  ),
  scalacOptions += "-Wconf:msg=@nowarn annotation does not suppress any warnings:s",
  scalacOptions ++= (if (sourceLevel.value == "future") Nil else Seq("-Werror")),
  credentials ++= Seq(Path.userHome / ".sbt" / "sonatype_credentials").filter(_.isFile).map(Credentials(_)),
  mimaPreviousArtifacts  := binaryCompatibleWith.map(organization.value %% moduleName.value % _),
)

lazy val unpublished = Seq(
  publish / skip        := true,
  mimaPreviousArtifacts := Set.empty,
)

lazy val jsonCore = project
  .in(file("json/core"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-json",
    libraryDependencies ++= Seq(Dependencies.Json.jsoniter, Dependencies.Json.jsoniterMacros % Test),
  )

lazy val circe = project
  .in(file("json/circe"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-circe",
    libraryDependencies ++= Seq(Dependencies.Json.circeCore, Dependencies.Json.circeParser, Dependencies.Json.circeGeneric % Test),
  )
  .dependsOn(jsonCore)

lazy val zioJson = project
  .in(file("json/zio"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-zio-json",
    libraryDependencies += Dependencies.Json.zioJson,
  )
  .dependsOn(jsonCore)

lazy val json = project
  .in(file("json"))
  .settings(commonSettings)
  .settings(unpublished)
  .aggregate(jsonCore, circe, zioJson)

lazy val core = project
  .in(file("core"))
  .settings(commonSettings)
  .settings(name := "opensearch4s-core", libraryDependencies += Dependencies.Bridge4s.core)
  .dependsOn(jsonCore)

lazy val aws = project
  .in(file("aws"))
  .settings(commonSettings)
  .settings(name := "opensearch4s-aws")
  .dependsOn(core)

lazy val testkit = project
  .in(file("testkit"))
  .settings(commonSettings)
  .settings(name := "opensearch4s-testkit")
  .dependsOn(core)

lazy val cats = project
  .in(file("runtime/cats"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-cats",
    libraryDependencies ++= Dependencies.Cats.all,
  )
  .dependsOn(core, testkit % "test->compile;test->test")

lazy val zio = project
  .in(file("runtime/zio"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-zio",
    libraryDependencies ++= Dependencies.Zio.all,
  )
  .dependsOn(core, testkit % "test->compile;test->test")

lazy val kyo = project
  .in(file("runtime/kyo"))
  .settings(commonSettings)
  .settings(
    name                  := "opensearch4s-kyo",
    mimaPreviousArtifacts := Set.empty,
    libraryDependencies ++= Dependencies.Kyo.all,
  )
  .dependsOn(core, testkit % "test->compile;test->test")

lazy val rapid = project
  .in(file("runtime/rapid"))
  .settings(commonSettings)
  .settings(
    name := "opensearch4s-rapid",
    libraryDependencies ++= Dependencies.Rapid.all,
  )
  .dependsOn(core, testkit % "test->compile;test->test")

lazy val ox = project
  .in(file("runtime/ox"))
  .settings(commonSettings)
  .settings(
    name                  := "opensearch4s-ox",
    mimaPreviousArtifacts := Set.empty,
    libraryDependencies ++= Dependencies.Ox.all,
  )
  .dependsOn(core, testkit % "test->compile;test->test")

lazy val runtime = project
  .in(file("runtime"))
  .settings(commonSettings)
  .settings(unpublished)
  .aggregate(cats, zio, kyo, rapid, ox)

lazy val docs = project
  .in(file("docs"))
  .settings(commonSettings)
  .settings(unpublished)
  .settings(
    name := "opensearch4s-docs",
    Compile / sourceGenerators += Def.task {
      Def.uncached(DocSnippets.generate((LocalRootProject / baseDirectory).value, (Compile / sourceManaged).value))
    }.taskValue,
    scalacOptions ~= (_.filterNot(option => option == "-Werror" || option.startsWith("-W"))),
    libraryDependencies ++= Seq(Dependencies.Cats.catsEffect3, Dependencies.Json.circeGeneric, Dependencies.Json.jsoniterMacros),
  )
  .dependsOn(cats, zio, kyo, rapid, ox, circe, zioJson, aws, testkit)

lazy val benchmarks = project
  .in(file("benchmarks"))
  .enablePlugins(JmhPlugin)
  .settings(commonSettings)
  .settings(unpublished)
  .settings(
    name := "opensearch4s-benchmarks",
    Jmh / dependencyClasspath += Attributed.blank((Compile / packageBin).value),
    libraryDependencies ++= Dependencies.Benchmarks.all ++ Seq(Dependencies.Json.circeGeneric, Dependencies.Json.circeParser, Dependencies.Json.jsoniterMacros),
  )
  .dependsOn(core, circe, zioJson, cats, zio, kyo, rapid, ox)

lazy val it = project
  .in(file("it"))
  .settings(commonSettings)
  .settings(unpublished)
  .settings(
    name              := "opensearch4s-it",
    scalaVersion      := Versions.scala3Next,
    sourceLevel       := "3.10",
    Test / fork       := true,
    parallelExecution := false,
    Test / envVars    := Def.uncached {
      Seq("DOCKER_HOST", "OPENSEARCH4S_TEST_IMAGE", "OPENSEARCH4S_TEST_URL", "OPENSEARCH4S_TEST_PASSWORD", "OPENSEARCH4S_TEST_CA")
        .flatMap(name => sys.env.get(name).map(name -> _))
        .toMap
    },
    libraryDependencies ++= Seq(
      Dependencies.Cats.catsEffect3,
      Dependencies.Cats.catsEffect3Testing,
      Dependencies.IntegrationTesting.testcontainers,
    ),
  )
  .dependsOn(core % "test->test", benchmarks % "test->test", cats, zio, kyo, rapid, ox)

lazy val root = project
  .in(file("."))
  .settings(commonSettings)
  .settings(unpublished)
  .settings(
    name                 := "opensearch4s",
    checkVulnerabilities := Def.uncached {
      val artifacts = publishedDependencies.all(ScopeFilter(inAggregates(ThisProject))).value.flatten.distinct
      val found     = Vulnerabilities.of(artifacts)

      found.foreach { case (artifact, advisories) => streams.value.log.error(s"$artifact: ${advisories.mkString(", ")}") }
      if (found.nonEmpty) sys.error(s"${found.size} of ${artifacts.size} dependencies have known vulnerabilities")
      streams.value.log.info(s"${artifacts.size} dependencies, no known vulnerabilities")
    },
  )
  .aggregate(json, core, aws, testkit, runtime, docs, benchmarks)
