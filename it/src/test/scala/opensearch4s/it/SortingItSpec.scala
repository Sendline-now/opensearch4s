package opensearch4s.it

import java.time.Instant

import scala.util.Random

import cats.effect.IO
import org.scalatest.Assertion

import opensearch4s.search.Cursor
import opensearch4s.json.JsonCodec
import opensearch4s.{Index, IndexSettings, Sort, SortMode}

import opensearch4s.runtime.cats.CatsInstances.given

object SortingItSpec:
  final case class Part(share: BigDecimal, ratio: Double, count: Int) derives JsonCodec

  object Parts extends opensearch4s.Fields[Part]:
    val share = field.scaledFloat(_.share, scalingFactor = 100)
    val ratio = field.number(_.ratio)
    val count = field.number(_.count)

    def of(value: Int): Part = Part(BigDecimal(value) / 100, value / 4.0, value)

  final case class Row(id: Int, price: BigDecimal, ratio: Double, weight: Float, amount: Long, day: Instant, name: String, part: Part, parts: List[Part])
      derives JsonCodec

  object Rows extends Index[Row, Int]("rows", _.id):
    val id     = field.number(_.id)
    val price  = field.scaledFloat(_.price, scalingFactor = 100)
    val ratio  = field.number(_.ratio)
    val weight = field.number(_.weight)
    val amount = field.number(_.amount)
    val day    = field.date(_.day)
    val name   = field.keyword(_.name)
    val part   = field.obj(_.part, Parts)
    val parts  = field.nested(_.parts, Parts)

    override def indexSettings: IndexSettings = IndexSettings.Default.withShards(2).withReplicas(0)

  val Count: Int = 10000

  val rows: Vector[Row] =
    val random = Random(7)
    Vector.tabulate(Count) { id =>
      val value = random.nextInt(50000)
      val price = BigDecimal(value) / 100
      Row(
        id,
        price,
        value / 4.0,
        value / 8f,
        value.toLong,
        Instant.ofEpochSecond(value.toLong),
        f"$value%05d",
        Parts.of(value),
        List(Parts.of(value), Parts.of(value + 100))
      )
    }

final class SortingItSpec extends OpenSearchItSpec:
  import SortingItSpec.*

  private lazy val (index, dropping) =
    val shared = client.index(Rows).named(freshName())
    (shared.create >> shared.saveAll(rows) >> shared.refresh).unsafeRunSync()
    (shared, shared.drop)

  override def afterAll(): Unit =
    dropping.unsafeRunSync()
    super.afterAll()

  private def pagesOf(sort: Sort[Row], cursor: Option[Cursor] = None): IO[Vector[Int]] =
    index.search.sort(sort, Rows.id.asc).limit(1000).after(cursor).run.flatMap { page =>
      val ids = page.documents.map(_.id).toVector
      if ids.isEmpty then IO.pure(ids) else pagesOf(sort, page.nextCursor).map(ids ++ _)
    }

  private def inOrder[K: Ordering](ascending: Sort[Row], descending: Sort[Row])(key: Row => K): IO[Assertion] =
    def expected(keys: Ordering[K]): Vector[Int] = rows.sortBy(row => (key(row), row.id))(using Ordering.Tuple2(using keys, Ordering.Int)).map(_.id)

    val cases = List(ascending -> expected(Ordering[K]), descending -> expected(Ordering[K].reverse))

    cases
      .foldLeft(IO.pure(succeed)) { case (done, (sort, ids)) =>
        for
          _        <- done
          first    <- index.search.sort(sort, Rows.id.asc).limit(100).documents
          pages    <- pagesOf(sort)
          streamed <- index.search.sort(sort, Rows.id.asc).batchSize(1000).stream.map(_.id).compile.toVector
        yield withClue(s"$sort: ") {
          first.map(_.id).toVector shouldBe ids.take(100)
          (pages == ids) shouldBe true
          (streamed == ids) shouldBe true
        }
      }
  end inOrder

  "Ten thousand documents over two shards" should {

    "come whole and in order by a scaled_float, on the first page, by cursor and in a stream" in inOrder(Rows.price.asc, Rows.price.desc)(_.price)

    "come whole and in order by a scaled_float inside an object" in
      inOrder((Rows.part / Parts.share).asc, (Rows.part / Parts.share).desc)(_.part.share)

    "come whole and in order by a scaled_float of nested documents" in
      inOrder(Rows.parts.sort(Parts.share.asc, SortMode.Max), Rows.parts.sort(Parts.share.desc, SortMode.Max))(_.parts.map(_.share).max)

    "come whole and in order by a Double of nested documents" in
      inOrder(Rows.parts.sort(Parts.ratio.asc, SortMode.Min), Rows.parts.sort(Parts.ratio.desc, SortMode.Min))(_.parts.map(_.ratio).min)

    "come whole and in order by an Int of nested documents" in
      inOrder(Rows.parts.sort(Parts.count.asc, SortMode.Min), Rows.parts.sort(Parts.count.desc, SortMode.Min))(_.parts.map(_.count).min)

    "come whole and in order by a Double" in inOrder(Rows.ratio.asc, Rows.ratio.desc)(_.ratio)

    "come whole and in order by a Float" in inOrder(Rows.weight.asc, Rows.weight.desc)(_.weight)

    "come whole and in order by a Long" in inOrder(Rows.amount.asc, Rows.amount.desc)(_.amount)

    "come whole and in order by a date" in inOrder(Rows.day.asc, Rows.day.desc)(_.day)

    "come whole and in order by a keyword" in inOrder(Rows.name.asc, Rows.name.desc)(_.name)

    "be grouped by a scaled_float under the very numbers they hold" in {
      index.search.aggregate((prices = Rows.price.terms(size = 50000))).aggregations.asserting { found =>
        found.prices.counts.toMap shouldBe rows.groupBy(_.price).view.mapValues(_.size.toLong).toMap
      }
    }

    "have the right ones on top inside an aggregation by a scaled_float" in {
      index.search
        .aggregate((dear = opensearch4s.aggregations.Agg.topHits(Rows, size = 10, sort = List(Rows.price.desc, Rows.id.asc))))
        .aggregations
        .asserting(_.dear.map(_.document.id) shouldBe rows.sortBy(row => (-row.price, row.id)).take(10).map(_.id).toList)
    }
  }
