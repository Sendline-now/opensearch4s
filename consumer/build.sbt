lazy val opensearch4sVersion = sys.env.getOrElse("OPENSEARCH4S_VERSION", "0.1.0")

name         := "opensearch4s-consumer"
scalaVersion := sys.env.getOrElse("CONSUMER_SCALA", "3.9.0")
run / fork   := true

scalacOptions ++= Seq("-Werror", "-deprecation", "-feature", "-unchecked", "-Wunused:all", "-Wvalue-discard")

resolvers ++= sys.env.get("OPENSEARCH4S_REPOSITORY").map(path => "opensearch4s" at file(path).toURI.toString)

libraryDependencies ++= Seq(
  "now.sendline" %% "opensearch4s-cats"     % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-zio"      % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-rapid"    % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-circe"    % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-zio-json" % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-aws"      % opensearch4sVersion,
  "now.sendline" %% "opensearch4s-testkit"  % opensearch4sVersion,
)
