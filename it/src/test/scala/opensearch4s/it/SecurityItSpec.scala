package opensearch4s.it

import java.util.UUID
import java.nio.file.{Files, Path}

import scala.concurrent.duration.DurationInt

import cats.effect.IO
import org.scalatest.BeforeAndAfterAll
import org.scalatest.wordspec.AsyncWordSpec
import org.scalatest.matchers.should.Matchers
import cats.effect.testing.scalatest.AsyncIOSpec
import org.testcontainers.containers.wait.strategy.Wait

import opensearch4s.json.RawJson
import opensearch4s.Catalogue.Products
import opensearch4s.http.{HttpMethod, HttpRequest, RetryPolicy}
import opensearch4s.runtime.cats.{CatsStream, OpenSearchClientResource}
import opensearch4s.{BulkCommand, ClientSettings, OpenSearchClient, OpenSearchError, OpenSearchTls, Query, Refresh}

import opensearch4s.runtime.cats.CatsInstances.given

final class SecurityItSpec extends AsyncWordSpec, AsyncIOSpec, Matchers, BeforeAndAfterAll:
  import SecurityItSpec.*

  private val password = s"Aa1-${UUID.randomUUID}"

  private val server = OpenSearchServer.container(
    Wait.forHttps("/_cluster/health?wait_for_status=yellow&timeout=60s").forPort(OpenSearchServer.Port).allowInsecure.withBasicCredentials("admin", password),
    "OPENSEARCH_INITIAL_ADMIN_PASSWORD" -> password,
  )

  private lazy val folder: Path = Files.createTempDirectory("opensearch4s-certificates")

  override def beforeAll(): Unit =
    super.beforeAll()
    server.start()
    Certificates.foreach(name => server.copyFileFromContainer(s"/usr/share/opensearch/config/$name", folder.resolve(name).toString))
  end beforeAll

  override def afterAll(): Unit =
    server.stop()
    Certificates.foreach(name => Files.deleteIfExists(folder.resolve(name)))
    Files.deleteIfExists(folder): Unit
    super.afterAll()
  end afterAll

  private def unauthenticated: ClientSettings =
    ClientSettings.of(s"https://${server.getHost}:${server.getMappedPort(OpenSearchServer.Port)}").withRetryPolicy(RetryPolicy(2, 10.millis, 10.millis))

  private def trusting: ClientSettings = unauthenticated.withSslContext(OpenSearchTls.trustingCa(folder.resolve(Authority)))

  private def as[A](settings: ClientSettings)(use: OpenSearchClient[IO, CatsStream[IO]] => IO[A]): IO[A] = OpenSearchClientResource[IO](settings).use(use)

  private def define(client: OpenSearchClient[IO, CatsStream[IO]], kind: String, name: String, definition: String): IO[Unit] =
    client
      .execute(HttpRequest(HttpMethod.Put, "_plugins", "_security", "api", kind, name).withBody(RawJson(definition)))
      .map(response => withClue(response.text)(response.status shouldBe 201): Unit)

  "A server with the security plugin" should {
    "serve a client that trusts its certificate authority and has the right password" in {
      as(trusting.withBasicAuth("admin", password)) { client =>
        val index = client.index(Products).named("secured").withRefresh(Refresh.Immediate)

        for
          alive    <- client.ping
          _        <- index.create
          _        <- index.saveAll(Shelf.all)
          found    <- index.search(Products.tags === "keyboard").documents
          streamed <- index.search.batchSize(2).stream.compile.toList
          _        <- index.drop
        yield
          alive shouldBe true
          found should contain theSameElementsAs List(Shelf.quiet, Shelf.loud)
          streamed should contain theSameElementsAs Shelf.all
      }
    }

    "refuse a wrong password, and none, as Unauthorized, also from ping" in {
      for
        wrong  <- as(trusting.withBasicAuth("admin", "not-it"))(_.index(Products).count.attempt)
        absent <- as(trusting)(_.index(Products).count.attempt)
        pinged <- as(trusting)(_.ping.attempt)
      yield
        wrong.left.toOption.get shouldBe an[OpenSearchError.Unauthorized]
        absent.left.toOption.get shouldBe an[OpenSearchError.Unauthorized]
        pinged.left.toOption.get shouldBe an[OpenSearchError.Unauthorized]
    }

    "call what a user may not do Forbidden, for one request and for a command of a bulk" in {
      val permissions = """{"cluster_permissions":["cluster_composite_ops"],"index_permissions":[{"index_patterns":["open"],"allowed_actions":["read"]}]}"""

      for
        _       <- as(trusting.withBasicAuth("admin", password)) { admin =>
                     define(admin, "roles", "reader", permissions) *>
                       define(admin, "internalusers", "reader", s"""{"password":"$password"}""") *>
                       define(admin, "rolesmapping", "reader", """{"users":["reader"]}""") *>
                       admin.index(Products).named("open").create
                   }
        answers <- as(trusting.withBasicAuth("reader", password)) { reader =>
                     val open = reader.index(Products).named("open")

                     for
                       count   <- open.count
                       written <- open.save(Shelf.quiet).attempt
                       bulk    <- open.attemptBulk(List(BulkCommand.Save(Shelf.quiet)))
                       erased  <- open.deleteAll(Query.all).attempt
                       other   <- reader.index(Products).named("closed").count.attempt
                     yield (count, List(written, erased, other), bulk)
                   }
      yield
        val (count, refused, bulk) = answers

        count shouldBe 0
        refused.foreach(_.left.toOption.get shouldBe an[OpenSearchError.Forbidden])
        bulk.failures.map(_.error.status) shouldBe Vector(403)
    }

    "not be talked to when its certificate is not trusted, whatever the credentials" in {
      as(unauthenticated.withBasicAuth("admin", password))(_.index(Products).count.attempt).asserting { refused =>
        refused.left.toOption.get shouldBe an[OpenSearchError.Unreachable]
        refused.left.toOption.get.getMessage should include("certification path")
      }
    }

    "know a client by its certificate" in {
      val certified = unauthenticated.withSslContext(OpenSearchTls.mutual(folder.resolve(Authority), folder.resolve(Certificate), folder.resolve(Key)))

      as(certified)(_.execute(HttpRequest(HttpMethod.Get, "_plugins", "_security", "whoami"))).asserting { response =>
        response.text should include("CN=kirk")
      }
    }
  }

object SecurityItSpec:
  private val Authority    = "root-ca.pem"
  private val Certificate  = "kirk.pem"
  private val Key          = "kirk-key.pem"
  private val Certificates = List(Authority, Certificate, Key)
