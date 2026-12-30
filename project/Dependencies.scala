import sbt.*

object Dependencies {

  object Versions {
    val scala3     = "3.9.0"
    val scala3Next = "3.10.1"

    val jsoniter = "2.45.0"
    val circe    = "0.14.17"
    val zioJson  = "1.1.3"

    val catsEffect3       = "3.7.2"
    val catsEffectTesting = "1.8.0"
    val fs2               = "3.16.0"

    val bridge4s = "1.0.1"

    val zio = "2.1.28"

    val kyo = "1.0.0-RC7"

    val rapid = "2.10.0"

    val ox = "1.1.3"

    val elastic4s       = "9.5.2"
    val opensearchJava  = "3.11.1"
    val jackson         = "2.23.1"
    val reactiveStreams = "1.0.4"

    val testcontainers = "2.0.5"

    val scalatest = "3.2.20"
  }

  object Json {
    val jsoniter       = "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-core"   % Versions.jsoniter
    val jsoniterMacros = "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-macros" % Versions.jsoniter
    val circeCore      = "io.circe"                              %% "circe-core"            % Versions.circe
    val circeParser    = "io.circe"                              %% "circe-parser"          % Versions.circe
    val circeGeneric   = "io.circe"                              %% "circe-generic"         % Versions.circe
    val zioJson        = "dev.zio"                               %% "zio-json"              % Versions.zioJson
  }

  object Bridge4s {
    val core       = "now.sendline" %% "bridge4s-core"        % Versions.bridge4s
    val fs2        = "now.sendline" %% "bridge4s-fs2"         % Versions.bridge4s
    val zioStreams = "now.sendline" %% "bridge4s-zio-streams" % Versions.bridge4s
    val kyo        = "now.sendline" %% "bridge4s-kyo"         % Versions.bridge4s
    val rapid      = "now.sendline" %% "bridge4s-rapid"       % Versions.bridge4s
    val ox         = "now.sendline" %% "bridge4s-ox"          % Versions.bridge4s
  }

  object Cats {
    val catsEffect3        = "org.typelevel" %% "cats-effect"                   % Versions.catsEffect3
    val catsEffect3Kernel  = "org.typelevel" %% "cats-effect-kernel"            % Versions.catsEffect3
    val catsEffect3Testing = "org.typelevel" %% "cats-effect-testing-scalatest" % Versions.catsEffectTesting % Test
    val fs2Core            = "co.fs2"        %% "fs2-core"                      % Versions.fs2

    val all: Seq[ModuleID] = Seq(Bridge4s.fs2, catsEffect3Kernel, fs2Core, catsEffect3 % Test, catsEffect3Testing)
  }

  object Zio {
    val zio        = "dev.zio" %% "zio"         % Versions.zio
    val zioStreams = "dev.zio" %% "zio-streams" % Versions.zio

    val all: Seq[ModuleID] = Seq(Bridge4s.zioStreams, zio, zioStreams)
  }

  object Kyo {
    val kyoCore    = "io.getkyo" %% "kyo-core"    % Versions.kyo
    val kyoData    = "io.getkyo" %% "kyo-data"    % Versions.kyo
    val kyoPrelude = "io.getkyo" %% "kyo-prelude" % Versions.kyo

    val all: Seq[ModuleID] = Seq(Bridge4s.kyo, kyoCore, kyoData, kyoPrelude).map(_.excludeAll(ExclusionRule("org.openjdk.jmh")))
  }

  object Rapid {
    val rapidCore = "com.outr" %% "rapid-core" % Versions.rapid

    val all: Seq[ModuleID] = Seq(Bridge4s.rapid, rapidCore)
  }

  object Ox {
    val oxCore = "com.softwaremill.ox" %% "core" % Versions.ox

    val all: Seq[ModuleID] = Seq(Bridge4s.ox, oxCore)
  }

  object Benchmarks {
    val elastic4sCore   = "nl.gn0s1s"                     %% "elastic4s-core"          % Versions.elastic4s
    val elastic4sCirce  = "nl.gn0s1s"                     %% "elastic4s-json-circe"    % Versions.elastic4s
    val elastic4sClient = "nl.gn0s1s"                     %% "elastic4s-client-esjava" % Versions.elastic4s
    val opensearchJava  = "org.opensearch.client"          % "opensearch-java"         % Versions.opensearchJava
    val jacksonTime     = "com.fasterxml.jackson.datatype" % "jackson-datatype-jsr310" % Versions.jackson
    val reactiveStreams = "org.reactivestreams"            % "reactive-streams"        % Versions.reactiveStreams

    val all: Seq[ModuleID] = Seq(elastic4sCore, elastic4sCirce, elastic4sClient, opensearchJava, jacksonTime, reactiveStreams)
  }

  object IntegrationTesting {
    val testcontainers = "org.testcontainers" % "testcontainers" % Versions.testcontainers % Test
  }

  object Testing {
    val scalatest = "org.scalatest" %% "scalatest" % Versions.scalatest % Test

    val all: Seq[ModuleID] = Seq(scalatest)
  }

}
