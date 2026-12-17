package opensearch4s.it

import java.time.{Instant, LocalDate, LocalDateTime, OffsetDateTime, ZoneOffset}

import cats.effect.IO

import opensearch4s.{Index, Query}
import opensearch4s.json.JsonCodec
import opensearch4s.fields.{Bounds, DateType, FractionalType, TextType}

import opensearch4s.runtime.cats.CatsInstances.given

object MomentItSpec:
  val Start: Instant = Instant.parse("2024-01-01T10:00:00Z")

  final case class Event(id: Int, at: Instant, local: LocalDateTime, offset: OffsetDateTime, day: LocalDate, code: Int) derives JsonCodec

  object Events extends Index[Event, Int]("events", _.id):
    val id     = field.number(_.id)
    val at     = field.date(_.at)
    val local  = field.date(_.local)
    val offset = field.date(_.offset)
    val day    = field.date(_.day)
    val code   = field.keyword(_.code)

  final case class Title(value: String)
  final case class Money(value: BigDecimal)
  final case class Day(value: LocalDate)

  object Title:
    given JsonCodec[Title] = JsonCodec[String].imap(Title(_))(_.value)
    given TextType[Title]  = TextType[String].as[Title]

  object Money:
    given JsonCodec[Money]      = JsonCodec[BigDecimal].imap(Money(_))(_.value)
    given FractionalType[Money] = FractionalType[BigDecimal].as[Money]

  object Day:
    given JsonCodec[Day] = JsonCodec[LocalDate].imap(Day(_))(_.value)
    given DateType[Day]  = DateType[LocalDate].as(Day(_))

  final case class Tick(id: Int, at: Instant, title: Title, price: Money, day: Day) derives JsonCodec

  object Ticks extends Index[Tick, Int]("ticks", _.id):
    val at    = field.date(_.at, _.nanoseconds)
    val title = field.text(_.title)
    val price = field.scaledFloat(_.price, scalingFactor = 100)
    val day   = field.date(_.day)

  val ticks: List[Tick] = List(1L, 2L, 1000L, 1000000L).zipWithIndex.map { (nanos, i) =>
    Tick(i + 1, Start.plusNanos(nanos), Title("a tick"), Money(BigDecimal(i) + 0.5), Day(LocalDate.of(2024, 1, i + 1)))
  }

  def event(id: Int, at: Instant): Event =
    Event(id, at, LocalDateTime.ofInstant(at, ZoneOffset.UTC), at.atOffset(ZoneOffset.ofHours(3)), at.atOffset(ZoneOffset.UTC).toLocalDate, id * 100)

  val events: List[Event] = List(0L, 500L, 40000L, 60000L, 3600000L).zipWithIndex.map((millis, i) => event(i + 1, Start.plusMillis(millis)))

final class MomentItSpec extends OpenSearchItSpec:
  import MomentItSpec.*

  private def found(index: Table[Event, Int])(query: Query[Event]): IO[List[Int]] = index.search(query).sort(Events.id.asc).documents.map(_.map(_.id))

  "A moment with no seconds, or no fraction of one" should {

    "be compared as that moment, not as the whole minute or second it starts" in {
      withIndex(Events) { index =>
        val (first, later) = (events.head, events(3))

        for
          _         <- index.saveAll(events)
          instants  <- found(index)(Events.at.gt(first.at))
          until     <- found(index)(Events.at.lte(first.at))
          exactly   <- found(index)(Events.at === first.at)
          several   <- found(index)(Events.at.in(first.at, later.at))
          locals    <- found(index)(Events.local.gt(first.local))
          upTo      <- found(index)(Events.local.lte(first.local))
          local     <- found(index)(Events.local === later.local)
          offsets   <- found(index)(Events.offset.gt(first.offset) && Events.offset.lt(later.offset))
          days      <- found(index)(Events.day === first.day)
          ranges    <- index.search.aggregate((parts = Events.at.ranges("minute" -> Bounds(gte = Some(first.at), lt = Some(later.at))))).aggregations
          deleted   <- index.deleteAll(Events.offset.lte(first.offset))
          remaining <- found(index)(Query.all)
        yield
          instants shouldBe List(2, 3, 4, 5)
          until shouldBe List(1)
          exactly shouldBe List(1)
          several shouldBe List(1, 4)
          locals shouldBe List(2, 3, 4, 5)
          upTo shouldBe List(1)
          local shouldBe List(4)
          offsets shouldBe List(2, 3)
          days shouldBe List(1, 2, 3, 4, 5)
          ranges.parts.counts shouldBe List("minute" -> 3L)
          deleted.deleted shouldBe 1L
          remaining shouldBe List(2, 3, 4, 5)
      }
    }
  }

  "A moment kept to the nanosecond" should {

    "be compared, sorted by and paged through without losing any of them" in {
      withIndex(Ticks) { index =>
        val page = index.search.sort(Ticks.at.desc).limit(2)

        for
          _       <- index.saveAll(ticks)
          later   <- index.search(Ticks.at.gt(ticks.head.at)).sort(Ticks.at.asc).documents
          exactly <- index.search(Ticks.at === ticks(1).at).documents
          first   <- page.run
          second  <- page.after(first.nextCursor).run
          stream  <- index.search.sort(Ticks.at.desc).batchSize(2).stream.compile.toList
          again   <- index.createIfAbsent
        yield
          later shouldBe ticks.tail
          exactly shouldBe List(ticks(1))
          (first.documents ++ second.documents) shouldBe ticks.reverse
          stream shouldBe ticks.reverse
          again shouldBe false
      }
    }
  }

  "A wrapper over a text, a price or a date" should {

    "be indexed as what it wraps" in {
      withIndex(Ticks) { index =>
        for
          _     <- index.saveAll(ticks)
          found <- index.search(Ticks.title.matches("tick")).filter(Ticks.price.gt(Money(BigDecimal("0.5"))) && Ticks.day.lte(Day(LocalDate.of(2024, 1, 3)))).count
          last  <- index.search.aggregate((last = Ticks.day.max)).aggregations
        yield
          found shouldBe 2L
          last.last shouldBe Some(Day(LocalDate.of(2024, 1, 4)))
      }
    }
  }

  "A number kept as a keyword" should {

    "be found and grouped as the number it is" in {
      withIndex(Events) { index =>
        for
          _      <- index.saveAll(events)
          one    <- found(index)(Events.code === 200)
          groups <- index.search.aggregate((codes = Events.code.terms)).aggregations
        yield
          one shouldBe List(2)
          groups.codes.keys.sorted shouldBe List(100, 200, 300, 400, 500)
      }
    }
  }
