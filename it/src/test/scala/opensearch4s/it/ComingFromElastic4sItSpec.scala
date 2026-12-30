package opensearch4s.it

import scala.concurrent.Future

import cats.effect.IO
import com.sksamuel.elastic4s.requests.common.RefreshPolicy
import com.sksamuel.elastic4s.fields.{DenseVectorField, FlattenedField}
import com.sksamuel.elastic4s.circe.{hitReaderWithCirce, indexableWithCirce}
import com.sksamuel.elastic4s.requests.searches.queries.Query as ElasticQuery
import com.sksamuel.elastic4s.requests.common.VersionType.External as ExternalVersion
import com.sksamuel.elastic4s.{ElasticClient, ElasticDsl, ElasticRequest, Handler, HttpClient, HttpEntity, HttpResponse, Response}

import opensearch4s.json.{notStored, JsonCodec, RawJson}
import opensearch4s.search.Total
import opensearch4s.results.{DocumentVersion, Versioned}
import opensearch4s.benchmarks.ComingFromElastic4sSideBySideSpec.{After, Before}
import opensearch4s.{BulkCommand, Index, OpenSearchError, Query, Update}

object ComingFromElastic4sItSpec:
  object Guessed extends Index[After.Product, String]("products", _.id):
    val id       = field.text(_.id)
    val idRaw    = field.variant(id, "keyword").keyword
    val title    = field.text(_.title)
    val brand    = field.text(_.brand)
    val brandRaw = field.variant(brand, "keyword").keyword

  final case class Part(id: String, attributes: Map[String, String]) derives JsonCodec

  object Parts extends Index[Part, String]("parts", _.id):
    val attributes = field.raw(_.attributes, RawJson("""{"type":"object"}"""))

  final case class Note(@notStored id: String = "", text: String) derives JsonCodec

  object Notes extends Index[Note, String]("notes", _.id):
    val text = field.text(_.text)

  val theirs: List[Before.Product] = List(
    Before.Product("1", "Quiet keyboards", "ACME", 79.5, 5),
    Before.Product("2", "Loud keyboard", "ACME", 49.5, 2),
    Before.Product("3", "Quiet mouse", "Other", 19.5, 9),
  )

  val ours: List[After.Product] = theirs.map(product => After.Product(product.id, product.title, product.brand, product.price, product.stock))

  val failingOnTwo: String =
    """{"script":{"script":"if (doc['id'].value == '2') { throw new IllegalArgumentException('boom') } return true"}}"""

  def answering(status: Int): ElasticClient[Future] =
    import scala.concurrent.ExecutionContext.Implicits.global

    ElasticClient(
      new HttpClient[Future]:
        def send(request: ElasticRequest): Future[HttpResponse] =
          Future.successful(HttpResponse(status, Some(HttpEntity.StringEntity("""{"error":{"type":"busy","reason":"later"}}""", None)), Map.empty))
        def close(): Future[Unit]                               = Future.unit
    )

final class ComingFromElastic4sItSpec extends OpenSearchItSpec:
  import ElasticDsl.*
  import ComingFromElastic4sItSpec.*

  private lazy val elastic: ElasticClient[Future] = Before.connect(OpenSearchServer.settings.nodes.head.toString)

  private def later[A](run: => Future[A]): IO[A] = IO.fromFuture(IO(run))

  private def run[T, U](request: T)(using Handler[T, U]): IO[Response[U]] = later(elastic.execute(request))

  private def fresh[A](use: Table[After.Product, String] => IO[A]): IO[A] =
    IO(client.index(After.Products).named(freshName())).bracket(use)(_.dropIfExists.void)

  private def withProducts[A](use: Table[After.Product, String] => IO[A]): IO[A] =
    fresh(products => products.create >> products.saveAll(ours) >> products.refresh >> use(products))

  private def hits(index: String, query: ElasticQuery): IO[Long] = run(search(index).query(query)).map(_.result.totalHits)

  override def afterAll(): Unit =
    later(elastic.close()).unsafeRunSync()
    super.afterAll()

  "The two programs of the guide" should {

    "do the same to one index" in {
      val products = client.index(After.Products)

      def everything(create: IO[Any], save: IO[Any], saveAll: IO[Any], update: IO[Any]) =
        for
          _          <- products.dropIfExists
          _          <- create
          _          <- save
          _          <- saveAll
          _          <- products.refresh
          read       <- products.get("1")
          oldRead    <- later(Before.read(elastic))
          found      <- After.find(products)
          oldFound   <- later(Before.find(elastic))
          average    <- After.aggregate(products)
          oldAverage <- later(Before.aggregate(elastic))
          streamed   <- After.all(products).compile.toList
          iterated   <- IO.blocking(Before.all(elastic).toList)
          _          <- update
          updated    <- products.get("1")
          same       <- products.mappingDifferences
        yield
          read shouldBe Some(ours.head)
          oldRead shouldBe Some(theirs.head)
          found.map(_.id) shouldBe List("2", "1")
          oldFound.map(_.id) shouldBe List("2", "1")
          average.toMap shouldBe Map("ACME" -> Some(64.5), "Other" -> Some(19.5))
          oldAverage.toMap shouldBe Map("ACME" -> 64.5, "Other" -> 19.5)
          streamed.toSet shouldBe ours.toSet
          iterated.toSet shouldBe theirs.toSet
          updated.map(product => (product.price, product.stock)) shouldBe Some((69.0, 4))
          same shouldBe Nil

      val old = everything(
        later(Before.create(elastic)),
        later(Before.save(elastic, theirs.head)),
        later(Before.saveAll(elastic, theirs)),
        later(Before.update(elastic)),
      )
      val now = everything(After.create(products), After.save(products, ours.head), After.saveAll(products, ours), After.update(products))

      (old >> now).guarantee(products.dropIfExists.void)
    }
  }

  "elastic4s against OpenSearch" should {

    "be refused where Elasticsearch has an API of its own" in {
      withProducts { products =>
        for
          pit       <- run(createPointInTime(products.name))
          knn       <- run(search(products.name).knn(knnQuery("vector", Seq(1.0, 2.0))))
          dense     <- run(createIndex(freshName()).mapping(properties(DenseVectorField("vector", dims = Some(2)))))
          flattened <- run(createIndex(freshName()).mapping(properties(FlattenedField("attributes"))))
          ilm       <- run(getIlmStatus)
        yield
          List(pit, knn, dense, flattened, ilm).map(_.status) shouldBe List.fill(5)(400)
          pit.body.get should include("no handler found")
          knn.error.reason should include("[knn]")
          dense.error.reason should include("dense_vector")
          flattened.error.reason should include("flattened")
          ilm.body.get should include("no handler found")
      }
    }

    "give an answer below 300 even when a part of the shards failed, which is an error here" in {
      fresh { products =>
        for
          _       <- run(createIndex(products.name).shards(3).mapping(properties(keywordField("id"))))
          _       <- products.saveAll(ours ++ List.tabulate(30)(number => ours.head.copy(id = s"more-$number")))
          _       <- products.refresh
          partial <- run(search(products.name).rawQuery(failingOnTwo))
          refused <- products.search(Query.raw(RawJson(failingOnTwo))).run.attempt
        yield
          partial.isSuccess shouldBe true
          partial.result.shards.failed shouldBe 1
          partial.result.totalHits should be < 33L
          refused.left.toOption.get shouldBe an[OpenSearchError.PartialResults]
      }
    }

    "throw instead of answering when an index request is refused with 429 or 503" in {
      def attempted(status: Int) = later(answering(status).execute(indexInto("products").doc(theirs.head))).attempt

      for
        conflict <- attempted(409)
        busy     <- attempted(429)
        down     <- attempted(503)
      yield
        conflict.map(_.error.`type`) shouldBe Right("busy")
        busy.left.toOption.get shouldBe a[RuntimeException]
        down.left.toOption.get shouldBe a[RuntimeException]
    }
  }

  "An index that exists" should {

    "have its guessed mapping reported, and accepted when it is declared as it is" in {
      fresh { products =>
        for
          _        <- run(indexInto(products.name).id("1").doc(theirs.head).refresh(RefreshPolicy.Immediate))
          mismatch <- products.createIfAbsent.attempt
          guessed   = client.index(Guessed).named(products.name)
          created  <- guessed.createIfAbsent
          left     <- guessed.mappingDifferences
          onText   <- hits(products.name, termQuery("brand", "ACME"))
          found    <- guessed.search(Guessed.brandRaw === "ACME").documents
        yield
          mismatch.left.toOption.get.getMessage should include("brand is text")
          created shouldBe false
          left shouldBe Nil
          onText shouldBe 0
          found shouldBe List(ours.head)
      }
    }
  }

  "An id that the documents do not have" should {

    "stay out of them when it is not stored, and be read from the hit" in {
      val notes = client.index(Notes).named(freshName())

      val checked =
        for
          _     <- notes.create
          _     <- run(indexInto(notes.name).id("7").doc("""{"text":"old"}"""))
          _     <- notes.save(Note("8", "new"))
          _     <- notes.refresh
          read  <- notes.get("7")
          hits  <- notes.search.run.map(_.hits.map(hit => hit.document.copy(id = hit.id)))
          texts <- notes.search.withRawDocuments.documents
        yield
          read shouldBe Some(Note("", "old"))
          hits.toSet shouldBe Set(Note("7", "old"), Note("8", "new"))
          texts.map(_.text).toSet shouldBe Set("""{"text":"old"}""", """{"text":"new"}""")

      checked.guarantee(notes.dropIfExists.void)
    }
  }

  "What differs" should {

    "be a missing index: a failure in the answer there, an error of the effect here" in {
      for
        old    <- run(search("no-such-index"))
        thrown <- IO(old.result).attempt
        now    <- client.index(After.Products).named("no-such-index").search.documents.attempt
      yield
        old.isError shouldBe true
        old.error.`type` shouldBe "index_not_found_exception"
        thrown.left.toOption.get shouldBe a[NoSuchElementException]
        now.left.toOption.get shouldBe an[OpenSearchError.IndexNotFound]
    }

    "be a missing document: a success that is not found there, None here" in {
      withProducts { products =>
        for
          old     <- run(get(products.name, "none"))
          now     <- products.get("none")
          deleted <- run(deleteById(products.name, "none"))
          gone    <- products.delete("none")
          updated <- run(updateById(products.name, "none").doc("stock" -> 1))
          missing <- products.update("none", Update.of[After.Product].set(_.stock, 1)).attempt
        yield
          old.isSuccess shouldBe true
          old.status shouldBe 404
          old.result.toOpt[Before.Product] shouldBe None
          now shouldBe None
          deleted.isSuccess shouldBe true
          gone shouldBe false
          updated.error.`type` shouldBe "document_missing_exception"
          missing.left.toOption.get shouldBe an[OpenSearchError.DocumentMissing]
      }
    }

    "be a bulk with a refused command: a success with failures there, BulkFailed here" in {
      withProducts { products =>
        for
          old       <- run(bulk(indexInto(products.name).id("8").doc("""{"stock":"many"}"""), indexInto(products.name).id("9").doc(theirs.head)))
          now       <- products.bulk(List(BulkCommand.Insert(ours.head), BulkCommand.Save(ours(1)))).attempt
          attempted <- products.attemptBulk(List(BulkCommand.Insert(ours.head), BulkCommand.Save(ours(1))))
        yield
          old.isSuccess shouldBe true
          old.result.failures.map(_.itemId) shouldBe Seq(0)
          old.result.successes.map(_.id) shouldBe Seq("9")
          now.left.toOption.get shouldBe an[OpenSearchError.BulkFailed]
          attempted.failures.map(_.position) shouldBe Vector(0)
          attempted.written.map(_.id) shouldBe Vector("2")
      }
    }

    "be an object in an update: merged there, replaced here" in {
      val name  = freshName()
      val parts = client.index(Parts).named(name)

      val checked =
        for
          _        <- parts.create
          _        <- parts.save(Part("1", Map("a" -> "1", "b" -> "2")))
          _        <- run(updateById(name, "1").doc("attributes" -> Map("a" -> "3")))
          merged   <- parts.get("1")
          _        <- parts.update("1", Update.of[Part].set(_.attributes, Map("a" -> "4")))
          replaced <- parts.get("1")
        yield
          merged.map(_.attributes) shouldBe Some(Map("a" -> "3", "b" -> "2"))
          replaced.map(_.attributes) shouldBe Some(Map("a" -> "4"))

      checked.guarantee(parts.dropIfExists.void)
    }

    "be the second must: it replaces the first there" in {
      withProducts { products =>
        for
          old <- hits(products.name, boolQuery().must(termQuery("brand", "ACME")).must(matchAllQuery()))
          now <- products.search.filter(After.Products.brand === "ACME").filter(Query.all).count
        yield
          old shouldBe 3
          now shouldBe 2
      }
    }
  }

  "What is the same" should {

    "be the page of ten and the total that stops at ten thousand" in {
      fresh { products =>
        for
          _    <- products.create
          _    <- products.saveAll(List.tabulate(10050)(number => ours.head.copy(id = number.toString)))
          _    <- products.refresh
          old  <- run(search(products.name))
          now  <- products.search.run
          full <- products.search.countingAll.run
          many <- products.search.count
        yield
          old.result.size shouldBe 10
          old.result.totalHits shouldBe 10000
          old.result.hits.total.relation shouldBe "gte"
          now.hits.size shouldBe 10
          now.total.map(total => (total.value, total.isExact)) shouldBe Some((10000L, false))
          full.total.map((total: Total) => (total.value, total.isExact)) shouldBe Some((10050L, true))
          many shouldBe 10050
      }
    }

    "be the version numbers, so one library can guard against the writes of the other" in {
      withProducts { products =>
        for
          read  <- run(get(products.name, "1")).map(_.result)
          seen   = DocumentVersion(read.seqNo, read.primaryTerm)
          _     <- products.replace(Versioned(ours.head.copy(stock = 1), seen))
          late  <- run(indexInto(products.name).id("1").doc(theirs.head).ifSeqNo(read.seqNo).ifPrimaryTerm(read.primaryTerm))
          again <- products.replace(Versioned(ours.head, seen)).attempt
        yield
          late.status shouldBe 409
          late.error.`type` shouldBe "version_conflict_engine_exception"
          again.left.toOption.get shouldBe an[OpenSearchError.VersionConflict]
      }
    }

    "be external versions" in {
      withProducts { products =>
        for
          _    <- run(indexInto(products.name).id("5").doc(theirs.head).version(42).versionType(ExternalVersion))
          old  <- products.saveVersion(ours.head.copy(id = "5"), version = 41).attempt
          _    <- products.saveVersion(ours.head.copy(id = "5"), version = 43)
          late <- run(indexInto(products.name).id("5").doc(theirs.head).version(42).versionType(ExternalVersion))
        yield
          old.left.toOption.get shouldBe an[OpenSearchError.VersionConflict]
          late.status shouldBe 409
      }
    }
  }
