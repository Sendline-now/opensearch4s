package opensearch4s.testkit

import java.util.Base64
import java.net.InetAddress
import java.security.KeyStore
import java.io.{File, IOException}
import java.nio.file.{Files, Path}
import java.security.interfaces.ECPrivateKey
import java.nio.charset.StandardCharsets.US_ASCII
import javax.net.ssl.{KeyManagerFactory, SSLContext, SSLParameters, TrustManagerFactory}

import org.scalatest.BeforeAndAfterAll
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import com.sun.net.httpserver.{HttpsConfigurator, HttpsParameters, HttpsServer}

import opensearch4s.http.RetryPolicy
import opensearch4s.{ClientSettings, OpenSearchClient, OpenSearchError, OpenSearchTls}

import opensearch4s.testkit.Sync.{bridge, effect}

object TlsSpec:
  private val Password = "password"

  final class Identity(folder: Path, name: String, algorithm: String):
    private val stored = folder.resolve(s"$name.p12")

    locally {
      val keytool   = Path.of(sys.props("java.home"), "bin", "keytool").toString
      val arguments = List("-genkeypair", "-alias", name, "-keyalg", algorithm, "-dname", s"CN=$name", "-ext", "san=ip:127.0.0.1", "-validity", "2") ++
        List("-storetype", "PKCS12", "-keystore", stored.toString, "-storepass", Password)
      val process   = ProcessBuilder((keytool :: arguments)*).redirectErrorStream(true).redirectOutput(File(s"$stored.log")).start()
      require(process.waitFor() == 0, Files.readString(Path.of(s"$stored.log")))
    }

    val store: KeyStore   = KeyStore.getInstance(stored.toFile, Password.toCharArray)
    val certificate: Path = pem(s"$name.pem", "CERTIFICATE", store.getCertificate(name).getEncoded)
    val key: Path         = pem(s"$name.key", "PRIVATE KEY", store.getKey(name, Password.toCharArray).getEncoded)

    def sec1Key: Path =
      store.getKey(name, Password.toCharArray) match
        case key: ECPrivateKey =>
          val secret = key.getS.toByteArray.dropWhile(_ == 0)
          val body   = Array[Byte](0x02, 0x01, 0x01, 0x04, secret.length.toByte) ++ secret
          pem(s"$name-sec1.key", "EC PRIVATE KEY", Array[Byte](0x30, body.length.toByte) ++ body)
        case other             => throw IllegalStateException(s"not an EC key: ${other.getAlgorithm}")

    def pem(file: String, label: String, content: Array[Byte]): Path =
      val encoded = String(Base64.getMimeEncoder.encode(content), US_ASCII)
      Files.writeString(folder.resolve(file), s"-----BEGIN $label-----\n$encoded\n-----END $label-----\n")
  end Identity

  private def serverContext(server: Identity, client: Identity, other: Identity): SSLContext =
    val keys    = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    keys.init(server.store, Password.toCharArray)
    val trusted = KeyStore.getInstance("PKCS12")
    trusted.load(null, null)
    List(client, other).foreach(known => trusted.setCertificateEntry(known.toString, known.store.getCertificate(known.store.aliases.nextElement())))
    val trust   = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    trust.init(trusted)
    val context = SSLContext.getInstance("TLS")
    context.init(keys.getKeyManagers, trust.getTrustManagers, null)
    context
  end serverContext

final class TlsSpec extends AnyWordSpec, Matchers, BeforeAndAfterAll:
  import TlsSpec.*

  private val folder  = Files.createTempDirectory("opensearch4s-tls")
  private val server  = Identity(folder, "server", "RSA")
  private val rsa     = Identity(folder, "rsa-client", "RSA")
  private val ec      = Identity(folder, "ec-client", "EC")
  private val unknown = Identity(folder, "unknown", "RSA")

  override def afterAll(): Unit =
    folder.toFile.listFiles.foreach(_.delete(): Unit)
    Files.delete(folder)

  private def infoOver(tls: SSLContext, needsClient: Boolean): String =
    val listening = HttpsServer.create(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    val secured   = serverContext(server, rsa, ec)

    listening.setHttpsConfigurator(
      new HttpsConfigurator(secured):
        override def configure(params: HttpsParameters): Unit =
          val parameters: SSLParameters = secured.getDefaultSSLParameters
          parameters.setNeedClientAuth(needsClient)
          params.setSSLParameters(parameters)
    )
    listening.createContext(
      "/",
      { exchange =>
        val body = """{"name":"node","cluster_name":"secured","version":{"distribution":"opensearch","number":"3.10.1"}}""".getBytes(US_ASCII)
        exchange.getResponseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, body.length.toLong)
        exchange.getResponseBody.write(body)
        exchange.close()
      },
    )
    listening.start()

    val settings = ClientSettings.of(s"https://127.0.0.1:${listening.getAddress.getPort}").withRetryPolicy(RetryPolicy.Never).withSslContext(tls)
    val client   = OpenSearchClient[Sync, Sync.Listed](settings).unsafeRun()

    try client.info.unsafeRun().version.number
    finally
      client.close.unsafeRun()
      listening.stop(0)
  end infoOver

  "A server with a certificate of a private CA" should {
    "be reached once the client trusts that CA" in {
      infoOver(OpenSearchTls.trustingCa(server.certificate), needsClient = false) shouldBe "3.10.1"
    }

    "be refused when the client trusts another one" in {
      an[OpenSearchError.Unreachable] should be thrownBy infoOver(OpenSearchTls.trustingCa(unknown.certificate), needsClient = false)
    }
  }

  "A server that asks for a client certificate" should {
    "take one with a PKCS#8 key, RSA or EC" in {
      infoOver(OpenSearchTls.mutual(server.certificate, rsa.certificate, rsa.key), needsClient = true) shouldBe "3.10.1"
      infoOver(OpenSearchTls.mutual(server.certificate, ec.certificate, ec.key), needsClient = true) shouldBe "3.10.1"
    }

    "take one with a SEC1 key" in {
      infoOver(OpenSearchTls.mutual(server.certificate, ec.certificate, ec.sec1Key), needsClient = true) shouldBe "3.10.1"
    }

    "refuse a client without one, and one it does not know" in {
      an[OpenSearchError] should be thrownBy infoOver(OpenSearchTls.trustingCa(server.certificate), needsClient = true)
      an[OpenSearchError] should be thrownBy
        infoOver(OpenSearchTls.mutual(server.certificate, unknown.certificate, unknown.key), needsClient = true)
    }
  }

  "A file that cannot be used" should {
    "be named in the error" in {
      val missing = folder.resolve("missing.pem")
      the[IOException] thrownBy OpenSearchTls.trustingCa(missing) should have message s"Could not load CA certificates from $missing"
    }

    "say that the key is encrypted" in {
      val encrypted = rsa.pem("encrypted.key", "ENCRYPTED PRIVATE KEY", Array[Byte](1, 2, 3))
      (the[IOException] thrownBy OpenSearchTls.mutual(server.certificate, rsa.certificate, encrypted)).getMessage should include("the key is encrypted")
    }
  }
