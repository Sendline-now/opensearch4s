package opensearch4s.it

import java.nio.file.Path
import java.time.Duration

import org.testcontainers.utility.DockerImageName
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.{Wait, WaitStrategy}

import opensearch4s.{ClientSettings, OpenSearchTls}

object OpenSearchServer:
  final class Container(image: String) extends GenericContainer[Container](DockerImageName.parse(image))

  val Port: Int = 9200

  lazy val settings: ClientSettings =
    val plain   = ClientSettings.of(sys.env.getOrElse("OPENSEARCH4S_TEST_URL", started()))
    val trusted = sys.env.get("OPENSEARCH4S_TEST_CA").fold(plain)(file => plain.withSslContext(OpenSearchTls.trustingCa(Path.of(file))))
    sys.env.get("OPENSEARCH4S_TEST_PASSWORD").fold(trusted)(trusted.withBasicAuth("admin", _))
  end settings

  def container(ready: WaitStrategy, environment: (String, String)*): Container =
    environment.foldLeft(
      Container(sys.env.getOrElse("OPENSEARCH4S_TEST_IMAGE", "opensearchproject/opensearch:3.10.1"))
        .withExposedPorts(Port)
        .withEnv("discovery.type", "single-node")
        .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms768m -Xmx768m")
        .waitingFor(ready.withStartupTimeout(Duration.ofMinutes(3)))
    )((described, variable) => described.withEnv(variable._1, variable._2))

  private def started(): String =
    val ready  = Wait.forHttp("/_cluster/health?wait_for_status=yellow&timeout=60s").forPort(Port)
    val server = container(ready, "DISABLE_SECURITY_PLUGIN" -> "true", "DISABLE_INSTALL_DEMO_CONFIG" -> "true")

    server.start()
    s"http://${server.getHost}:${server.getMappedPort(Port)}"
  end started
