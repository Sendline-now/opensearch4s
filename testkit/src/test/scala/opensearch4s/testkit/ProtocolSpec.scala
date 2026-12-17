package opensearch4s.testkit

import java.io.IOException
import java.net.ConnectException
import java.net.http.HttpTimeoutException

import scala.concurrent.duration.DurationInt

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.*
import opensearch4s.search.Cursor
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.aggregations.{Agg, BucketOrder}
import opensearch4s.http.{HttpMethod, HttpRequest, RetryPolicy}
import opensearch4s.results.{ByQueryResult, DocumentVersion, Versioned, WriteOutcome}

import Sync.{bridge, effect, streamable}

object ProtocolSpec:
  final case class Book(id: String, title: String, year: Int) derives JsonCodec

  object Books extends Index[Book, String]("books", _.id):
    val id    = field.keyword(_.id)
    val title = field.text(_.title)
    val year  = field.number(_.year)

  final case class Line(text: String) derives JsonCodec

  object Lines extends KeylessIndex[Line]("lines"):
    val text = field.text(_.text)

  final case class Note(id: String, raw: RawJson) derives JsonCodec

  object Notes extends Index[Note, String]("notes", _.id)

  final case class Measure(id: String, value: Double) derives JsonCodec

  object Measures extends Index[Measure, String]("measures", _.id)

  final case class Review(stars: Int, weight: BigDecimal) derives JsonCodec

  object Reviews extends Fields[Review]:
    val stars  = field.number(_.stars)
    val weight = field.scaledFloat(_.weight, scalingFactor = 10)

  final case class Offer(id: String, title: String, price: BigDecimal, reviews: List[Review]) derives JsonCodec

  object Offers extends Index[Offer, String]("offers", _.id):
    val id      = field.keyword(_.id)
    val title   = field.text(_.title, _.analyzer("english").norms(false))
    val exact   = field.variant(title, "raw").keyword
    val price   = field.scaledFloat(_.price, scalingFactor = 100)
    val reviews = field.nested(_.reviews, Reviews)

  val OffersMapping: String =
    """{"offers-1":{"mappings":{"properties":{"id":{"type":"keyword"},"title":{"type":"text","norms":false,"analyzer":"english","fields":{"raw":{"type":"keyword"}}},""" +
      """"price":{"type":"scaled_float","scaling_factor":100.0},"reviews":{"type":"nested","properties":{"stars":{"type":"integer"},"weight":{"type":"scaled_float","scaling_factor":10.0}}}}}}}"""

  val Dune: String            = """{"id":"1","title":"Dune","year":1965}"""
  val Written: Answer         =
    Answer.Json(201, """{"_index":"books","_id":"1","result":"created","_shards":{"total":1,"successful":1,"failed":0},"_seq_no":4,"_primary_term":2}""")
  val Retries: ClientSettings = FakeBackend.Settings.withRetryPolicy(RetryPolicy(attempts = 3, firstDelay = 10.millis, longestDelay = 1.second))

final class ProtocolSpec extends AnyWordSpec, Matchers:
  import ProtocolSpec.*

  private def booksOf(backend: FakeBackend, settings: ClientSettings = FakeBackend.Settings): OpenSearchIndex[Sync, Sync.Listed, Book, String] =
    OpenSearchClient.fromBackend[Sync, Sync.Listed](settings, backend).index(Books)

  private def offersOf(backend: FakeBackend): OpenSearchIndex[Sync, Sync.Listed, Offer, String] =
    OpenSearchClient.fromBackend[Sync, Sync.Listed](FakeBackend.Settings, backend).index(Offers)

  "An index" should {

    "be taken for created when it has the mapping of its definition" in {
      val backend = FakeBackend.inOrder(Answer.ok(""), Answer.ok(OffersMapping))
      offersOf(backend).createIfAbsent.unsafeRun() shouldBe false
      backend.requests.map(_.toString) shouldBe List("HEAD /offers", "GET /offers/_mapping")
    }

    "not be taken for created when the server guessed its mapping before" in {
      val guessed =
        """{"offers":{"mappings":{"properties":{"id":{"type":"text","fields":{"keyword":{"type":"keyword","ignore_above":256}}},"title":{"type":"text"},""" +
          """"price":{"type":"float"},"reviews":{"properties":{"stars":{"type":"long"}}}}}}}"""
      val failed  = intercept[OpenSearchError.MappingMismatch](offersOf(FakeBackend.inOrder(Answer.ok(""), Answer.ok(guessed))).createIfAbsent.unsafeRun())

      failed.differences.map(_.path) shouldBe List("id", "title.analyzer", "price", "reviews")
      failed.getMessage should include("price is float in offers and scaled_float in the definition")
    }

    "tell a field it only lacks from one it has another way" in {
      val older = OffersMapping.replace(""","fields":{"raw":{"type":"keyword"}}""", "").replace("100.0", "10.0")
      val found = offersOf(FakeBackend.inOrder(Answer.ok(older))).mappingDifferences.unsafeRun()

      found.map(difference => (difference.path, difference.served, difference.isPermanent)) shouldBe
        List(("title.raw", None, false), ("price.scaling_factor", Some("10.0"), true))
      offersOf(FakeBackend.inOrder(Answer.ok(""), Answer.ok(OffersMapping.replace(""","fields":{"raw":{"type":"keyword"}}""", "")))).createIfAbsent
        .unsafeRun() shouldBe false
    }

    "write through an alias, a pipeline and an outer version when told to" in {
      val backend = FakeBackend.inOrder(Written, Written, Written, Answer.ok("""{"_id":"1","result":"deleted"}"""), Answer.savedAll("1", "1"))
      val books   = booksOf(backend).requiringAlias.withPipeline("stamp")
      val book    = Book("1", "Dune", 1965)

      books.save(book).unsafeRun()
      books.update("1", Update.of[Book].set(_.year, 1)).unsafeRun()
      books.saveVersion(book, 7).unsafeRun()
      books.deleteVersion("1", 8).unsafeRun() shouldBe true
      books.bulk(List(BulkCommand.SaveVersion(book, 7), BulkCommand.DeleteVersion("1", 8))).unsafeRun()

      val through = Map("require_alias" -> "true", "pipeline" -> "stamp")
      backend.requests.map(_.params) shouldBe List(
        through,
        Map("require_alias" -> "true", "retry_on_conflict" -> "3"),
        through ++ Map("version" -> "7", "version_type" -> "external"),
        Map("version"       -> "8", "version_type"         -> "external"),
        through,
      )
      backend.requests.last.body.linesIterator.toList shouldBe List(
        """{"index":{"_id":"1","version":7,"version_type":"external"}}""",
        Dune,
        """{"delete":{"_id":"1","version":8,"version_type":"external"}}""",
      )
    }

    "change its settings, but not its aliases that way" in {
      val backend = FakeBackend.inOrder(Answer.acknowledged)
      booksOf(backend).updateSettings(IndexSettings.Default.withReplicas(0).withoutRefresh).unsafeRun()
      backend.requests.map(r => (r.toString, r.body)) shouldBe List(("PUT /books/_settings", """{"number_of_replicas":0,"refresh_interval":"-1"}"""))
      an[IllegalArgumentException] should be thrownBy booksOf(backend).updateSettings(IndexSettings.Default.withAlias("x")).unsafeRun()
    }

    "call a missing index by that name when many documents are asked for" in {
      val answer = Answer.ok("""{"docs":[{"_index":"books","_id":"1","error":{"type":"index_not_found_exception","reason":"no such index [books]"}}]}""")
      intercept[OpenSearchError.IndexNotFound](booksOf(FakeBackend.inOrder(answer)).getMany(List("1")).unsafeRun()).details.status shouldBe 404
    }

    "send a document under its own id, escaped, and report what became of it" in {
      val backend = FakeBackend.inOrder(Written)
      val written = booksOf(backend).withRefresh(Refresh.WaitFor).withRouting("r 1").save(Book("a/b c", "Dune", 1965)).unsafeRun()

      written shouldBe results.Written("1", WriteOutcome.Created, Some(DocumentVersion(4, 2)))
      backend.requests.map(r => (r.toString, r.params, r.body)) shouldBe
        List(("PUT /books/_doc/a%2Fb%20c", Map("refresh" -> "wait_for", "routing" -> "r 1"), """{"id":"a/b c","title":"Dune","year":1965}"""))
    }

    "let the server name a document that has no id, and refuse an empty one" in {
      val backend = FakeBackend.inOrder(Written)
      OpenSearchClient.fromBackend[Sync, Sync.Listed](FakeBackend.Settings, backend).index(Lines).save(Line("x")).unsafeRun().id shouldBe "1"
      backend.requests.map(_.toString) shouldBe List("POST /lines/_doc")
      an[IllegalArgumentException] should be thrownBy booksOf(backend).get("").unsafeRun()
    }

    "tell a missing document from a missing index" in {
      booksOf(FakeBackend.inOrder(Answer.Json(404, """{"_index":"books","_id":"1","found":false}"""))).get("1").unsafeRun() shouldBe None
      an[OpenSearchError.IndexNotFound] should be thrownBy
        booksOf(FakeBackend.inOrder(Answer.error(404, "index_not_found_exception", "no such index [books]"))).get("1").unsafeRun()
    }

    "replace a document only in the version it was read" in {
      val backend = FakeBackend.inOrder(Answer.error(409, "version_conflict_engine_exception", "current version is newer"))
      val read    = Versioned(Book("1", "Dune", 1965), DocumentVersion(4, 2))
      an[OpenSearchError.VersionConflict] should be thrownBy booksOf(backend).replace(read.map(_.copy(year = 1966))).unsafeRun()
      backend.requests.head.params shouldBe Map("if_seq_no" -> "4", "if_primary_term" -> "2")
    }

    "change or delete a document only in the version expected, without the server retrying" in {
      val backend = FakeBackend.inOrder(Written, Answer.ok("""{"_id":"1","result":"deleted"}"""), Written)
      val version = DocumentVersion(4, 2)
      booksOf(backend).update("1", Update.of[Book].set(_.year, 1), version).unsafeRun()
      booksOf(backend).delete("1", version).unsafeRun() shouldBe true
      booksOf(backend).update("1", Update.of[Book].set(_.year, 1)).unsafeRun()
      backend.requests.map(_.params) shouldBe
        List(Map("if_seq_no" -> "4", "if_primary_term" -> "2"), Map("if_seq_no" -> "4", "if_primary_term" -> "2"), Map("retry_on_conflict" -> "3"))
    }

    "be retried by the server after a conflict as often as told" in {
      val backend = FakeBackend.inOrder(Written, Answer.savedAll("1"))
      val books   = booksOf(backend).withConflictRetries(9)
      val change  = Update.of[Book].increment(_.year, 1)
      books.update("1", change).unsafeRun()
      books.bulk(List(BulkCommand.Update("1", change))).unsafeRun()
      backend.requests.head.params shouldBe Map("retry_on_conflict" -> "9")
      backend.requests.last.body should startWith("""{"update":{"_id":"1","retry_on_conflict":9}}""")
    }

    "refuse the ids and names that a path would swallow, in a bulk too" in {
      val backend = FakeBackend.inOrder()
      List("", ".", "..").foreach { name =>
        withClue(s"'$name': ") {
          an[IllegalArgumentException] should be thrownBy booksOf(backend).delete(name).unsafeRun()
          an[IllegalArgumentException] should be thrownBy booksOf(backend).getMany(List(name)).unsafeRun()
          an[IllegalArgumentException] should be thrownBy booksOf(backend).save(Book(name, "x", 1)).unsafeRun()
          an[IllegalArgumentException] should be thrownBy booksOf(backend).saveAll(List(Book(name, "x", 1))).unsafeRun()
          an[IllegalArgumentException] should be thrownBy booksOf(backend).named(name)
          an[IllegalArgumentException] should be thrownBy HttpRequest(HttpMethod.Delete, "books", name)
        }
      }
      backend.requests shouldBe Nil
    }

    "drop one index, never a pattern of them" in {
      val backend = FakeBackend.inOrder()
      List("*", "books-*", "a,b", "_all").foreach(name => an[IllegalArgumentException] should be thrownBy booksOf(backend).named(name).dropIfExists.unsafeRun())
      backend.requests shouldBe Nil
    }

    "ask for many documents at once, and for none without a request" in {
      val backend = FakeBackend.inOrder(Answer.ok(s"""{"docs":[{"_id":"1","found":true,"_source":$Dune},{"_id":"2","found":false}]}"""))
      booksOf(backend).getMany(List("1", "2")).unsafeRun() shouldBe Map("1" -> Book("1", "Dune", 1965))
      booksOf(backend).getMany(Nil).unsafeRun() shouldBe Map.empty
      backend.requests.map(_.body) shouldBe List("""{"ids":["1","2"]}""")
    }

    "say which field of which document does not fit" in {
      val error =
        intercept[OpenSearchError.DecodingFailed](booksOf(FakeBackend.inOrder(Answer.hits(Dune, """{"id":"2","title":"x","year":"old"}"""))).search.run.unsafeRun())
      error.error.path shouldBe List("hits", "hits", "1", "_source", "year")
    }
  }

  "A bulk" should {
    val commands = List(BulkCommand.Save(Book("1", "Dune", 1965)), BulkCommand.Delete("2"), BulkCommand.Update("3", Update.of[Book].set(_.year, 1)))

    "write a line per action and document" in {
      val backend = FakeBackend.inOrder(
        Answer.ok(
          """{"errors":false,"items":[{"index":{"_id":"1","result":"created","status":201}},{"delete":{"_id":"2","result":"not_found","status":404}},{"update":{"_id":"3","result":"updated","status":200}}]}"""
        )
      )
      val result  = booksOf(backend).bulk(commands).unsafeRun()

      result.written.map(_.outcome) shouldBe Vector(WriteOutcome.Created, WriteOutcome.Missing, WriteOutcome.Updated)
      backend.requests.head.contentType shouldBe "application/x-ndjson"
      backend.requests.head.body shouldBe
        s"""{"index":{"_id":"1"}}
           |$Dune
           |{"delete":{"_id":"2"}}
           |{"update":{"_id":"3","retry_on_conflict":3}}
           |{"doc":{"year":1}}
           |""".stripMargin.replace("\r", "")
    }

    "fail when any command failed, and name it" in {
      def backend = FakeBackend.inOrder(
        Answer.ok(
          """{"errors":true,"items":[{"index":{"_id":"1","result":"created","status":201}},{"delete":{"_id":"2","status":400,"error":{"type":"bad","reason":"no"}}},{"update":{"_id":"3","result":"noop","status":200}}]}"""
        )
      )
      val error   = intercept[OpenSearchError.BulkFailed](booksOf(backend).bulk(commands).unsafeRun())
      error.result.failures.map(failure => (failure.position, failure.id, failure.error.kind)) shouldBe Vector((1, Some("2"), "bad"))
      error.getMessage shouldBe "1 of 3 bulk commands failed; the first: 400 bad: no"
      booksOf(backend).attemptBulk(commands).unsafeRun().written should have size 2
    }

    "send again only what a busy node refused, keeping the positions" in {
      val refused = """{"_id":"x","status":429,"error":{"type":"rejected_execution_exception","reason":"queue is full"}}"""
      val backend = FakeBackend.inOrder(
        Answer.ok(s"""{"errors":true,"items":[{"index":{"_id":"1","result":"created","status":201}},{"delete":$refused},{"update":$refused}]}"""),
        Answer.ok(
          """{"errors":true,"items":[{"delete":{"_id":"2","result":"deleted","status":200}},{"update":{"_id":"3","status":404,"error":{"type":"document_missing_exception","reason":"gone"}}}]}"""
        ),
      )
      val result  = booksOf(backend, Retries).attemptBulk(commands).unsafeRun()
      result.written.map(_.id) shouldBe Vector("1", "2")
      result.failures.map(_.position) shouldBe Vector(2)
      backend.requests.last.body should startWith("""{"delete":{"_id":"2"}}""")
    }

    "repeat what was refused as often and as slowly as the retry policy says" in {
      val refused = Answer.ok("""{"errors":true,"items":[{"index":{"_id":"1","status":429,"error":{"type":"rejected_execution_exception","reason":"queue is full"}}}]}""")
      val one     = List(Book("1", "Dune", 1965))

      val never = FakeBackend.answering { case _ => refused }
      an[OpenSearchError.BulkFailed] should be thrownBy booksOf(never).saveAll(one).unsafeRun()
      never.requests should have size 1

      Sync.sleeps.clear()
      val thrice = FakeBackend.answering { case _ => refused }
      an[OpenSearchError.BulkFailed] should be thrownBy booksOf(thrice, Retries).saveAll(one).unsafeRun()
      thrice.requests should have size 3
      Sync.sleeps should have size 2
    }

    "keep the results it has when a later request of it fails" in {
      def done(id: Int): String = s"""{"index":{"_id":"$id","result":"created","status":201}}"""
      val many                  = List.tabulate(4)(i => Book(i.toString, "x" * 100, i))
      val settings              = FakeBackend.Settings.withMaxBulkBytes(320)
      val backend               = FakeBackend.inOrder(Answer.ok(s"""{"errors":false,"items":[${done(0)},${done(1)}]}"""), Answer.Broken(IOException("reset")))
      val failed                = intercept[OpenSearchError.BulkInterrupted](booksOf(backend, settings).saveAll(many).unsafeRun())

      failed.result.written.map(_.position) shouldBe Vector(0, 1)
      failed.reason shouldBe an[OpenSearchError.ConnectionLost]
      an[OpenSearchError.ConnectionLost] should be thrownBy booksOf(FakeBackend.inOrder(Answer.Broken(IOException("reset"))), settings).saveAll(many).unsafeRun()
    }

    "keep the results it has when a later document of it has no JSON form" in {
      val backend  = FakeBackend.inOrder(Answer.ok("""{"errors":false,"items":[{"index":{"_id":"1","result":"created","status":201}}]}"""))
      val measured = OpenSearchClient.fromBackend[Sync, Sync.Listed](FakeBackend.Settings.withMaxBulkBytes(20), backend).index(Measures)
      val failed   = intercept[OpenSearchError.BulkInterrupted](measured.saveAll(List(Measure("1", 1.0), Measure("2", 2.0), Measure("3", Double.NaN))).unsafeRun())

      failed.result.written.map(_.id) shouldBe Vector("1")
      failed.reason shouldBe an[IllegalArgumentException]
    }

    "tell how far a stream of documents got before it failed" in {
      def saved(ids: Int*): Answer =
        Answer.ok(ids.map(id => s"""{"index":{"_id":"$id","result":"created","status":201}}""").mkString("""{"errors":false,"items":[""", ",", "]}"))

      val backend = FakeBackend.inOrder(saved(0, 1), saved(2, 3), Answer.error(403, "security_exception", "no"))
      val many    = Sync(() => List.tabulate(6)(i => Book(i.toString, "x", i)))
      val failed  = intercept[OpenSearchError.SaveStreamFailed](booksOf(backend).saveStream(many, chunkSize = 2).unsafeRun())
      (failed.saved, failed.reason.getClass) shouldBe (4L, classOf[OpenSearchError.Forbidden])
    }

    "put the results of a retried bulk back in the order of its commands" in {
      val refused                  = """{"index":{"_id":"x","status":429,"error":{"type":"rejected_execution_exception","reason":"queue is full"}}}"""
      def done(id: String): String = s"""{"index":{"_id":"$id","result":"created","status":201}}"""
      val backend                  = FakeBackend.inOrder(
        Answer.ok(s"""{"errors":true,"items":[$refused,${done("B")},${done("C")}]}"""),
        Answer.ok(s"""{"errors":false,"items":[${done("A")}]}"""),
      )
      val lines                    = OpenSearchClient.fromBackend[Sync, Sync.Listed](Retries, backend).index(Lines)
      lines.saveAll(List(Line("a"), Line("b"), Line("c"))).unsafeRun().written.map(done => (done.position, done.id)) shouldBe Vector((0, "A"), (1, "B"), (2, "C"))
    }

    "keep a document on one line, so that nothing in it is taken for a command" in {
      val notes   = OpenSearchClient.fromBackend[Sync, Sync.Listed](FakeBackend.Settings, _: FakeBackend).index(Notes)
      val smuggle = RawJson("[\n{\"delete\":{\"_index\":\"other\",\"_id\":\"victim\"}},\n{\"x\":\"a\\nb\"}]")
      val backend = FakeBackend.inOrder(Answer.ok("""{"errors":false,"items":[{"index":{"_id":"1","result":"created","status":201}}]}"""))
      notes(backend).saveAll(List(Note("1", smuggle))).unsafeRun()

      val lines = backend.requests.head.body.linesIterator.toList
      lines should have size 2
      opensearch4s.json.JsonBytes.readString[Note](lines.last).raw.as[List[RawJson]].last.text should include("\"a\\nb\"")
    }

    "go in several requests when it is larger than one may be, with the positions of the whole" in {
      val backend = FakeBackend.answering { case request =>
        val ids = request.body.linesIterator.filter(_.startsWith("""{"index":""")).map(_.drop("""{"index":{"_id":"""".length).takeWhile(_ != '"')).toList
        Answer.ok(ids.map(id => s"""{"index":{"_id":"$id","result":"created","status":201}}""").mkString("""{"errors":false,"items":[""", ",", "]}"))
      }
      val many    = List.tabulate(5)(i => Book(i.toString, "x" * (if i == 3 then 500 else 20), i))
      val result  = booksOf(backend, FakeBackend.Settings.withMaxBulkBytes(200)).saveAll(many).unsafeRun()

      result.written.map(done => (done.position, done.id)) shouldBe Vector.tabulate(5)(i => (i, i.toString))
      backend.requests.map(_.body.linesIterator.size / 2) shouldBe List(2, 1, 1, 1)
    }

    "not be sent when there is nothing in it" in {
      val backend = FakeBackend.inOrder()
      booksOf(backend).saveAll(Nil).unsafeRun().isSuccess shouldBe true
      backend.requests shouldBe Nil
    }
  }

  "An answer that is not one of OpenSearch" should {
    val book  = Book("1", "Dune", 1965)
    val other = Answer.ok("""{"message":"hello"}""")

    def refused[T](answer: Answer)(call: OpenSearchIndex[Sync, Sync.Listed, Book, String] => Sync[T]): String =
      intercept[OpenSearchError.DecodingFailed](call(booksOf(FakeBackend.inOrder(answer))).unsafeRun()).error.getMessage

    "never be taken for success or for nothing found" in {
      refused(other)(_.search.run) shouldBe "hits: the field is missing"
      refused(other)(_.count) shouldBe "count: the field is missing"
      refused(other)(_.save(book)) shouldBe "result: the field is missing"
      refused(other)(_.get("1")) shouldBe "found: the field is missing"
      refused(other)(_.create) shouldBe "acknowledged: the field is missing"
      refused(other)(_.refresh) shouldBe "_shards: the field is missing"
      refused(Answer.ok("<html>log in</html>"))(_.drop) should include("expected an object")
      an[OpenSearchError.Rejected] should be thrownBy
        booksOf(FakeBackend.inOrder(Answer.Json(404, """{"message":"no route"}"""))).delete("1").unsafeRun()
    }

    "be noticed when it answers fewer commands or documents than were sent" in {
      refused(other)(_.saveAll(List(book, book))) shouldBe "2 answers were expected in 'items', not 0"
      refused(Answer.savedAll("1"))(_.saveAll(List(book, book))) shouldBe "2 answers were expected in 'items', not 1"
      refused(Answer.savedAll("1", "2"))(_.saveAll(List(book))) shouldBe "more answers than the 1 commands sent"
      refused(Answer.ok("""{"docs":[]}"""))(_.getMany(List("1"))) shouldBe "1 answers were expected in 'docs', not 0"
    }

    "be told from a change the cluster did not confirm in time" in {
      an[OpenSearchError.NotAcknowledged] should be thrownBy booksOf(FakeBackend.inOrder(Answer.ok("""{"acknowledged":false}"""))).create.unsafeRun()
    }
  }

  "A change by query" should {
    val halfway =
      """{"took":5,"timed_out":false,"total":1000,"updated":600,"deleted":0,"version_conflicts":0,"failures":[{"index":"books","id":"7","cause":{"type":"rejected_execution_exception","reason":"queue is full"},"status":429}]}"""

    "not be sent again after a part of it was done, and say what that part was" in {
      val backend = FakeBackend.inOrder(Answer.Json(429, halfway), Answer.ok("{}"))
      val error   = intercept[OpenSearchError.ByQueryFailed](booksOf(backend, Retries).updateAll(Query.all, Update.of[Book].increment(_.year, 1)).unsafeRun())

      backend.requests should have size 1
      error.result shouldBe ByQueryResult(total = 1000, updated = 600, deleted = 0, versionConflicts = 0)
      error.failures.map(_.kind) shouldBe Vector("rejected_execution_exception")
    }

    "fail when a shard could not be searched, or the time ran out" in {
      val unsearched = """{"timed_out":false,"total":0,"updated":0,"failures":[{"shard":0,"index":"books","status":503,"reason":{"type":"boom","reason":"disk"}}]}"""
      val late       = """{"timed_out":true,"total":9,"deleted":4,"failures":[]}"""
      intercept[OpenSearchError.ByQueryFailed](booksOf(FakeBackend.inOrder(Answer.Json(503, unsearched))).deleteAll(Query.all).unsafeRun()).failures
        .map(_.reason) shouldBe
        Vector("disk")
      intercept[OpenSearchError.ByQueryFailed](booksOf(FakeBackend.inOrder(Answer.Json(408, late))).deleteAll(Query.all).unsafeRun()).result.deleted shouldBe 4
    }

    "not be sent when the Update changes nothing" in {
      val backend = FakeBackend.inOrder()
      an[IllegalArgumentException] should be thrownBy booksOf(backend).updateAll(Query.all, Update.of[Book]).unsafeRun()
      backend.requests shouldBe Nil
    }

    "be rejected as any other request when nothing was done" in {
      an[OpenSearchError.TooManyRequests] should be thrownBy
        booksOf(FakeBackend.inOrder(Answer.error(429, "circuit_breaking_exception", "too large")), Retries).deleteAll(Query.all).unsafeRun()
    }
  }

  "A search" should {

    "render everything it was asked for" in {
      booksOf(FakeBackend.inOrder())
        .search(Books.title.matches("dune"))
        .filter(Books.year.gte(1960))
        .filter(Books.year.lt(1970))
        .sort(Books.year.desc, Books.id.asc)
        .limit(5)
        .skip(10)
        .countingAll
        .highlight(Books.title)
        .selectAs[(title: String, year: Int)]
        .body
        .text shouldBe
        """{"query":{"bool":{"must":[{"match":{"title":{"query":"dune"}}}],"filter":[{"bool":{"must":[{"range":{"year":{"gte":1960}}},{"range":{"year":{"lt":1970}}}]}}]}},""" +
        """"size":5,"from":10,"sort":[{"year":{"order":"desc"}},{"id":{"order":"asc"}}],"_source":["title","year"],"highlight":{"fields":{"title":{}}},"track_total_hits":true}"""
    }

    "read a projection as a named tuple or a smaller case class" in {
      final case class Card(title: String, year: Int)
      val source = """{"title":"Dune","year":1965}"""
      booksOf(FakeBackend.inOrder(Answer.hits(source))).search.selectAs[(title: String, year: Int)].documents.unsafeRun().map(_.title) shouldBe List("Dune")
      booksOf(FakeBackend.inOrder(Answer.hits(source))).search.selectAs[Card].documents.unsafeRun() shouldBe List(Card("Dune", 1965))
      "booksOf(FakeBackend.inOrder()).search.selectAs[(titel: String)]" shouldNot compile
      "booksOf(FakeBackend.inOrder()).search.selectAs[(year: String)]" shouldNot compile
    }

    "give each aggregation back under its name and with its type" in {
      val backend = FakeBackend.inOrder(
        Answer.ok(
          """{"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"failed":0},"hits":{"total":{"value":3,"relation":"eq"},"max_score":null,"hits":[]},
            |"aggregations":{"oldest":{"value":1965.0},"byYear":{"doc_count_error_upper_bound":0,"sum_other_doc_count":1,"buckets":[{"key":1965,"doc_count":2,"titles":{"value":2}}]}}}""".stripMargin
        )
      )
      val aggs    = booksOf(backend).search
        .aggregate((byYear = Books.year.terms(size = 1, order = BucketOrder.KeyAscending).aggregate((titles = Books.id.cardinality)), oldest = Books.year.min))
        .aggregations
        .unsafeRun()

      val firstYear: Int         = aggs.byYear.buckets.head.key
      val titles: Long           = aggs.byYear.buckets.head.aggs.titles
      val oldest: Option[Double] = aggs.oldest
      (firstYear, titles, oldest, aggs.byYear.otherCount) shouldBe (1965, 2L, Some(1965.0), 1L)

      backend.requests.head.body shouldBe
        """{"query":{"match_all":{}},"size":0,"aggs":{"byYear":{"terms":{"field":"year","size":1,"order":{"_key":"asc"}},"aggs":{"titles":{"cardinality":{"field":"id"}}}},"oldest":{"min":{"field":"year"}}}}"""
    }

    "refuse an answer that covers only some of the shards, unless told otherwise" in {
      def backend = FakeBackend.inOrder(
        Answer.ok(
          """{"took":1,"timed_out":false,"_shards":{"total":2,"successful":1,"failed":1,"failures":[{"shard":0,"reason":{"type":"boom","reason":"disk"}}]},"hits":{"hits":[]}}"""
        )
      )
      intercept[OpenSearchError.PartialResults](booksOf(backend).search.run.unsafeRun()).getMessage should include("boom: disk")
      booksOf(backend).search.allowPartialResults.run.unsafeRun().isPartial shouldBe true
    }

    "call a shard that failed, or is not there, PartialResults in every request that reads the index" in {
      val failed  = Answer.Json(
        400,
        """{"error":{"root_cause":[{"type":"script_exception","reason":"runtime error"}],"type":"search_phase_execution_exception","reason":"Partial shards failure","phase":"query","grouped":true,"failed_shards":[]},"status":400}""",
      )
      val missing = Answer.Json(
        503,
        """{"error":{"root_cause":[],"type":"search_phase_execution_exception","reason":"","caused_by":{"type":"search_phase_execution_exception","reason":"Search rejected due to missing shards [[books][0]]. Consider using `allow_partial_search_results`"}},"status":503}""",
      )
      val all     = Answer.Json(
        400,
        """{"error":{"root_cause":[{"type":"query_shard_exception","reason":"bad"}],"type":"search_phase_execution_exception","reason":"all shards failed"},"status":400}""",
      )

      def books(answer: Answer) = booksOf(FakeBackend.answering { case _ => answer })

      List(failed, missing).foreach { answer =>
        an[OpenSearchError.PartialResults] should be thrownBy books(answer).search.run.unsafeRun()
        an[OpenSearchError.PartialResults] should be thrownBy books(answer).search.stream.unsafeRun()
        an[OpenSearchError.PartialResults] should be thrownBy books(answer).deleteAll(Query.all).unsafeRun()
        an[OpenSearchError.PartialResults] should be thrownBy books(answer).updateAll(Query.all, Update.of[Book].set(_.year, 1)).unsafeRun()
      }
      intercept[OpenSearchError.PartialResults](books(failed).search.run.unsafeRun()).reason.map(_.kind) shouldBe Some("script_exception")
      an[OpenSearchError.InvalidRequest] should be thrownBy books(all).search.run.unsafeRun()

      val uncounted = Answer.ok("""{"count":5,"_shards":{"total":3,"successful":2,"skipped":0,"failed":0}}""")
      an[OpenSearchError.PartialResults] should be thrownBy books(uncounted).count.unsafeRun()
      books(uncounted).search.allowPartialResults.count.unsafeRun() shouldBe 5
    }

    "sort by a scaled_float or a nested field behind a constant, because the server loses documents when they stand first" in {
      val constant = """{"opensearch4s.absent":{"order":"asc","unmapped_type":"long"}}"""
      val price    = """{"price":{"order":"desc"}}"""
      val id       = """{"id":{"order":"asc"}}"""

      def sortOf(first: Sort[Offer], rest: Sort[Offer]*): String =
        """"sort":\[.*]""".r.findFirstIn(offersOf(FakeBackend.inOrder()).search.sort(first, rest*).body.text).get

      sortOf(Offers.price.desc, Offers.id.asc) shouldBe s""""sort":[$constant,$price,$id]"""
      sortOf(Offers.price.desc.withMode(SortMode.Min).withMissingFirst) should startWith(s""""sort":[$constant,""")
      sortOf(Offers.id.asc, Offers.price.desc) shouldBe s""""sort":[$id,$price]"""
      sortOf(Offers.reviews.sort(Reviews.weight.asc, SortMode.Max)) should startWith(s""""sort":[$constant,""")
      sortOf(Offers.reviews.sort(Reviews.stars.asc, SortMode.Max)) should startWith(s""""sort":[$constant,""")

      val tops = offersOf(FakeBackend.inOrder()).search.aggregate((cheap = Agg.topHits(Offers, size = 1, sort = List(Offers.price.asc))))
      tops.body.text should include(constant)
    }

    "take its sorts as a list, and refuse a cursor that another sort made" in {
      val answer  = Answer.ok(
        """{"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"failed":0},"hits":{"hits":[{"_index":"books","_id":"1","_score":null,"_source":{"id":"1","title":"Dune","year":1965},"sort":[1965]}]}}"""
      )
      val byYear  = List(Books.year.asc)
      val backend = FakeBackend.answering { case _ => answer }
      val books   = booksOf(backend)
      val token   = books.search.sort(byYear).run.unsafeRun().nextCursor.get.token
      val cursor  = Cursor.parse(token).toOption

      books.search.sort(Books.year.asc).after(cursor).run.unsafeRun().hits should have size 1
      backend.requests.last.body should include(""""search_after":[1965]""")
      an[OpenSearchError.CursorMismatch] should be thrownBy books.search.sort(Books.year.desc).after(cursor).run.unsafeRun()
      an[OpenSearchError.CursorMismatch] should be thrownBy books.search.sort(Nil).after(cursor).documents.unsafeRun()
      an[IllegalArgumentException] should be thrownBy books.search.sort(Books.year.asc).after(cursor).skip(1).documents.unsafeRun()
      backend.requests should have size 2

      List("", "x", "W10", "eA").foreach(text => withClue(text)(Cursor.parse(text).isLeft shouldBe true))
    }

    "pass what a nested sort is told on to the sort inside" in {
      val sort = Offers.reviews.sort(Reviews.stars.asc, SortMode.Max).withMissingFirst.withMode(SortMode.Min)
      offersOf(FakeBackend.inOrder()).search.sort(sort).body.text should include(
        """{"reviews.stars":{"order":"asc","missing":"_first","mode":"min","nested":{"path":"reviews"}}}"""
      )
    }

    "read the key of a scaled_float bucket as the number that was stored, not as the server multiplies it out" in {
      val answer = Answer.ok(
        """{"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"failed":0},"hits":{"hits":[]},"aggregations":{"prices":{"buckets":[{"key":498.84000000000003,"doc_count":2}]}}}"""
      )
      offersOf(FakeBackend.inOrder(answer)).search.aggregate((prices = Offers.price.terms)).aggregations.unsafeRun().prices.keys shouldBe List(BigDecimal("498.84"))
    }

    "call an answer without the aggregations it was asked for DecodingFailed" in {
      val asked = booksOf(FakeBackend.inOrder(Answer.hits())).search.aggregate((oldest = Books.year.min)).aggregations

      intercept[OpenSearchError.DecodingFailed](asked.unsafeRun()).error.path shouldBe List("aggregations")
    }

    "filter after the aggregations, escape a highlight and pass on what it has no method for" in {
      val body = booksOf(FakeBackend.inOrder()).search
        .postFilter(Books.year.gte(1960))
        .highlight(search.Highlight.of(Books.title).escapingHtml)
        .withRaw("timeout", RawJson("\"1s\""))
        .withRaw("timeout", RawJson("\"2s\""))
        .body
        .text

      body should include(""""post_filter":{"range":{"year":{"gte":1960}}}""")
      body should include(""""highlight":{"encoder":"html",""")
      body should endWith(""","timeout":"2s"}""")
      an[IllegalArgumentException] should be thrownBy booksOf(FakeBackend.inOrder()).search.withRaw("size", RawJson("1"))
    }

    "let a raw _source replace the fields of a view" in {
      val body = booksOf(FakeBackend.inOrder()).search
        .selectAs[(title: String, year: Int)]
        .withRaw("_source", RawJson("""{"excludes":["notes"]}"""))
        .body
        .text

      body should endWith(""""_source":{"excludes":["notes"]}}""")
      body.split("_source", -1) should have size 2
    }

    "hand over the parts of an answer it does not know" in {
      val answer = Answer.ok(
        s"""{"took":1,"timed_out":false,"suggest":{"s":[1]},"_shards":{"total":1,"successful":1,"failed":0},"hits":{"hits":[{"_id":"1","fields":{"year":[1965]},"_source":$Dune,"_explanation":{}}]},"profile":{}}"""
      )
      val result = booksOf(FakeBackend.inOrder(answer)).search.run.unsafeRun()

      result.raw.view.mapValues(_.text).toMap shouldBe Map("suggest" -> """{"s":[1]}""", "profile" -> "{}")
      result.hits.head.raw("fields").as[Map[String, List[Int]]] shouldBe Map("year" -> List(1965))
      result.documents shouldBe List(Book("1", "Dune", 1965))
    }

    "keep a page with a document that does not fit, when asked to" in {
      val strange = """{"id":"2","title":"x","year":"old"}"""
      def books   = booksOf(FakeBackend.inOrder(Answer.hits(Dune, strange)))

      books.search.withDecodingErrors.documents.unsafeRun().map(_.left.map(_.path)) shouldBe List(Right(Book("1", "Dune", 1965)), Left(List("year")))
      books.search.withRawDocuments.documents.unsafeRun().map(_.text) shouldBe List(Dune, strange)
    }

    "count with the same conditions it searches with" in {
      val backend = FakeBackend.inOrder(Answer.ok("""{"count":5,"_shards":{"total":1,"successful":1,"failed":0}}"""))
      booksOf(backend).search(Books.title.matches("x")).minScore(0.5).postFilter(Books.year.gte(1960)).count.unsafeRun() shouldBe 5
      backend.requests.head.params shouldBe Map("min_score" -> "0.5")
      backend.requests.head.body shouldBe
        """{"query":{"bool":{"must":[{"match":{"title":{"query":"x"}}}],"filter":[{"range":{"year":{"gte":1960}}}]}}}"""
    }
  }

  "A stream" should {

    "scroll page by page in index order, and give the scroll back" in {
      val backend = FakeBackend.inOrder(Answer.scrolled("s1")(Dune, Dune), Answer.scrolled("s2")(Dune), Answer.ok("{}"))
      booksOf(backend).search.batchSize(2).stream.unsafeRun() should have size 3

      backend.requests.map(r => (r.toString, r.body)) shouldBe List(
        ("POST /books/_search", """{"query":{"match_all":{}},"size":2,"sort":["_doc"]}"""),
        ("POST /_search/scroll", """{"scroll":"60000ms","scroll_id":"s1"}"""),
        ("DELETE /_search/scroll", """{"scroll_id":["s2"]}"""),
      )
    }

    "stop at the limit, and skip what it was told to" in {
      val backend = FakeBackend.inOrder(Answer.scrolled("s")(Dune, Dune), Answer.scrolled("s")(Dune, Dune), Answer.ok("{}"))
      booksOf(backend).search.batchSize(2).skip(1).limit(3).stream.unsafeRun() should have size 3
      backend.requests should have size 3
    }

    "take a single request when the limit fits one page" in {
      val backend = FakeBackend.inOrder(Answer.hits(Dune))
      booksOf(backend).search.limit(10).stream.unsafeRun() should have size 1
      backend.requests.map(_.toString) shouldBe List("POST /books/_search")
    }

    "give the scroll back when a later page fails" in {
      val backend = FakeBackend.inOrder(Answer.scrolled("s")(Dune), Answer.error(500, "boom", "x"), Answer.ok("{}"))
      an[OpenSearchError.Failed] should be thrownBy booksOf(backend).search.batchSize(1).stream.unsafeRun()
      backend.requests.last.toString shouldBe "DELETE /_search/scroll"
    }
  }

  "The client" should {

    "go to the next node when one cannot be reached, even with a write" in {
      val settings = ClientSettings.of("http://a:9200", "http://b:9200")
      val backend  = FakeBackend.answering {
        case request if request.node.contains("//a") => Answer.Broken(ConnectException("refused"))
        case _                                       => Written
      }
      val books    = booksOf(backend, settings)
      books.save(Book("1", "Dune", 1965)).unsafeRun()
      books.save(Book("1", "Dune", 1965)).unsafeRun()
      backend.requests.map(_.node) shouldBe List("http://a:9200", "http://b:9200", "http://b:9200")
    }

    "try every node that may be up before it gives up, without counting them as attempts" in {
      val settings = ClientSettings.of("http://a:9200", "http://b:9200", "http://c:9200").withRetryPolicy(RetryPolicy.Never)
      val lastIsUp = FakeBackend.answering {
        case request if request.node.contains("//c") => Written
        case _                                       => Answer.Broken(ConnectException("refused"))
      }
      booksOf(lastIsUp, settings).save(Book("1", "Dune", 1965)).unsafeRun().id shouldBe "1"
      lastIsUp.requests.map(_.node) shouldBe List("http://a:9200", "http://b:9200", "http://c:9200")

      val allDown = FakeBackend.answering { case _ => Answer.Broken(ConnectException("refused")) }
      an[OpenSearchError.Unreachable] should be thrownBy booksOf(allDown, settings).save(Book("1", "Dune", 1965)).unsafeRun()
      allDown.requests should have size 3
    }

    "try a node that failed again as soon as it has rested" in {
      val settings = ClientSettings.of("http://a:9200", "http://b:9200").withNodeRest(1.nano)
      val backend  = FakeBackend.answering {
        case request if request.node.contains("//a") => Answer.Broken(ConnectException("refused"))
        case _                                       => Written
      }
      val books    = booksOf(backend, settings)
      List.fill(2)(books.save(Book("1", "Dune", 1965)).unsafeRun())
      backend.requests.map(_.node) shouldBe List("http://a:9200", "http://b:9200", "http://a:9200", "http://b:9200")
    }

    "repeat a read after an outage, but a write only when it was turned away" in {
      val outage = Answer.Json(503, "<html>down</html>")
      val reads  = FakeBackend.inOrder(outage, Answer.Broken(IOException("reset")), Answer.hits(Dune))
      booksOf(reads, Retries).search.documents.unsafeRun() should have size 1

      val writes = FakeBackend.inOrder(outage, Written)
      intercept[OpenSearchError.Failed](booksOf(writes, Retries).save(Book("1", "Dune", 1965)).unsafeRun()).details.reason shouldBe "<html>down</html>"

      val busy = FakeBackend.inOrder(Answer.error(429, "rejected", "busy"), Written)
      booksOf(busy, Retries).save(Book("1", "Dune", 1965)).unsafeRun().id shouldBe "1"
    }

    "say that a write may have been done when its answer was lost" in {
      val backend = FakeBackend.inOrder(Answer.Broken(IOException("connection reset")))
      intercept[OpenSearchError.ConnectionLost](booksOf(backend, Retries).save(Book("1", "Dune", 1965)).unsafeRun()).getMessage should include("may have been done")
      backend.requests should have size 1
      an[OpenSearchError.Unreachable] should be thrownBy
        booksOf(FakeBackend.answering { case _ => Answer.Broken(ConnectException("refused")) }, Retries).save(Book("1", "Dune", 1965)).unsafeRun()
    }

    "wait as long as the server asks, unless that is longer than it may" in {
      def busy(seconds: Int): Answer = Answer.Json(429, "", Vector("retry-after" -> seconds.toString))
      Sync.sleeps.clear()
      booksOf(FakeBackend.inOrder(busy(1), Answer.hits(Dune)), Retries).search.documents.unsafeRun() should have size 1
      Sync.sleeps.toList shouldBe List(1.second)
      an[OpenSearchError.TooManyRequests] should be thrownBy booksOf(FakeBackend.inOrder(busy(60), Answer.hits(Dune)), Retries).search.documents.unsafeRun()

      val tomorrow = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusDays(1).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
      val dated    = FakeBackend.inOrder(Answer.Json(429, "", Vector("Retry-After" -> tomorrow)), Answer.hits(Dune))
      an[OpenSearchError.TooManyRequests] should be thrownBy booksOf(dated, Retries).search.documents.unsafeRun()
      dated.requests should have size 1

      val past = Answer.Json(429, "", Vector("Retry-After" -> "Wed, 21 Oct 2015 07:28:00 GMT"))
      booksOf(FakeBackend.inOrder(past, Answer.hits(Dune)), Retries).search.documents.unsafeRun() should have size 1
    }

    "send a raw request with its own headers, and repeat it only if told to" in {
      val busy    = Answer.error(429, "rejected", "busy")
      val backend = FakeBackend.inOrder(busy, busy, Answer.Json(200, "{}", Vector("X-Opaque-Id" -> "7")))
      val client  = OpenSearchClient.fromBackend[Sync, Sync.Listed](Retries, backend)
      val request = HttpRequest(HttpMethod.Post, "_reindex").withHeader("X-Opaque-Id", "7")

      client.execute(request).unsafeRun().status shouldBe 429
      client.execute(request.withRepeat(http.Repeat.WhenRefused)).unsafeRun().header("x-opaque-id") shouldBe Some("7")
      backend.requests.map(_.headers) shouldBe List.fill(3)(Map("X-Opaque-Id" -> "7"))
    }

    "tell a node that does not answer from one that does not let it in" in {
      def ping(answer: Answer): Boolean = OpenSearchClient.fromBackend[Sync, Sync.Listed](FakeBackend.Settings, FakeBackend.inOrder(answer)).ping.unsafeRun()
      ping(Answer.ok("")) shouldBe true
      ping(Answer.Broken(ConnectException("refused"))) shouldBe false
      ping(Answer.Json(503, "")) shouldBe false
      an[OpenSearchError.Unauthorized] should be thrownBy ping(Answer.Json(401, ""))
    }

    "name the request that timed out, and not send it again" in {
      val backend = FakeBackend.inOrder(Answer.Broken(HttpTimeoutException("request timed out")))
      intercept[OpenSearchError.Timeout](booksOf(backend, Retries).withTimeout(2.seconds).search.run.unsafeRun()).getMessage shouldBe
        "POST /books/_search got no answer within 2 seconds"
      backend.requests should have size 1
    }

    "send the credentials, and keep them out of the settings' text" in {
      val settings = FakeBackend.Settings.withBasicAuth("admin", "secret")
      val backend  = FakeBackend.inOrder(Answer.ok("""{"_shards":{"total":1,"successful":1,"failed":0}}"""))
      booksOf(backend, settings).refresh.unsafeRun()
      backend.requests.head.headers shouldBe Map("Authorization" -> "Basic YWRtaW46c2VjcmV0")
      settings.toString should not include "secret"
    }

    "keep a password out of the message when a node address is refused" in {
      List(
        "https://admin:secret@host:9200",
        "https://admin:secret#1@host:9200",
        "https://admin:secret%1@host:9200",
        "https://admin:1/secret@host:9200",
        "http://admin:secret@my_host:9200",
        "admin:secret@host:9200",
      ).foreach { address =>
        val message = intercept[IllegalArgumentException](ClientSettings.of(address)).getMessage
        message should include("withBasicAuth")
        message should not include "secret"
      }
      List("search-1:9200", "http://my_host:9200", "http://a b:9200").foreach { address =>
        intercept[IllegalArgumentException](ClientSettings.of(address)).getMessage should include(address)
      }
    }

    "read a prepared error whose reason has quotes" in {
      val backend = FakeBackend.inOrder(Answer.error(400, "mapper_parsing_exception", "failed to parse field [a] of type \"x\""))
      val error   = the[OpenSearchError] thrownBy booksOf(backend).search.run.unsafeRun()
      error.getMessage should include("""failed to parse field [a] of type "x"""")
    }
  }
