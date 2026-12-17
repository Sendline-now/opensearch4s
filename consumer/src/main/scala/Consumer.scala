import cats.effect.{IO, IOApp}
import io.circe.{Decoder, Encoder}

import opensearch4s.{Index, Update}
import opensearch4s.circe.CirceCodec
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.testkit.{Answer, FakeBackend}
import opensearch4s.runtime.cats.OpenSearchClientResource
import opensearch4s.aws.{AwsCredentials, AwsService, AwsSigV4}

import opensearch4s.runtime.cats.CatsInstances.given

enum Cover derives JsonCodec:
  case Paper
  case Hard(colour: String)

final case class Author(name: String, born: Option[Int]) derives JsonCodec

final case class Price(amount: BigDecimal)

object Price:
  given Encoder[Price] = Encoder[BigDecimal].contramap(_.amount)
  given Decoder[Price] = Decoder[BigDecimal].map(Price(_))

  given JsonCodec[Price] = CirceCodec()

final case class Book(id: String, title: String, year: Int, author: Author, cover: Cover, price: Price) derives JsonCodec

object Books extends Index[Book, String]("books", _.id):
  val title = field.text(_.title)
  val year  = field.number(_.year)

object Consumer extends IOApp.Simple:
  private val dune = Book("1", "Dune", 1965, Author("Frank Herbert", None), Cover.Hard("red"), Price(BigDecimal("9.90")))

  private def expecting[A](what: String)(actual: A, expected: A): IO[Unit] =
    IO.raiseUnless(actual == expected)(AssertionError(s"$what: expected $expected, got $actual"))

  def run: IO[Unit] =
    val source  = RawJson.of(dune).text
    val years   = """{"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":0},"hits":{"total":{"value":1,"relation":"eq"},"hits":[]},"aggregations":{"oldest":{"value":1965.0}}}"""
    val backend = FakeBackend.answering {
      case request if request.body.contains("aggs") => Answer.ok(years)
      case request if request.path.endsWith("_search")      => Answer.hits(source)
      case request if request.path.contains("_update")      => Answer.ok("""{"_index":"books","_id":"1","_version":2,"result":"updated","_seq_no":1,"_primary_term":1}""")
    }

    val signed = FakeBackend.Settings.withAuthentication(AwsSigV4("eu-central-1", AwsService.Managed)(() => AwsCredentials("key", "secret", None)))

    OpenSearchClientResource.fromBackend[IO](signed, backend).use { client =>
      val books = client.index(Books)

      for
        found    <- books.search(Books.title.matches("dune") && Books.year.lt(1970)).documents
        picked   <- books.search.selectAs[(title: String, year: Int)].documents
        streamed <- books.search(Books.year.gte(1900)).stream.compile.toList.attempt
        oldest   <- books.search.aggregate((oldest = Books.year.min)).aggregations
        _        <- books.update("1", Update.of[Book].set(_.title, "Dune Messiah").increment(_.year, 4))
        _        <- expecting("documents")(found, List(dune))
        _        <- expecting("selectAs")(picked, List((title = "Dune", year = 1965)))
        _        <- expecting("stream")(streamed, Right(List(dune)))
        _        <- expecting("aggregate")(oldest.oldest, Some(1965))
        _        <- expecting("signature")(backend.requests.forall(_.headers.contains("Authorization")), true)
        _        <- IO.println(s"opensearch4s works on Java ${Runtime.version}")
      yield ()
    }
  end run
