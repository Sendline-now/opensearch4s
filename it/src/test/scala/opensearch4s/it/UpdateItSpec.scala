package opensearch4s.it

import cats.effect.IO

import opensearch4s.results.WriteOutcome
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.http.{HttpMethod, HttpRequest}
import opensearch4s.Catalogue.{Product, Products, Status}
import opensearch4s.it.Shelf.{display, loud, mouse, quiet}
import opensearch4s.{Index, OpenSearchError, Query, Script, Update}

object UpdateItSpec:
  final case class Counter(id: String, total: Long, small: Int, ratio: Double, price: BigDecimal) derives JsonCodec

  object Counters extends Index[Counter, String]("counters", _.id):
    val total = field.number(_.total)
    val small = field.number(_.small)
    val ratio = field.number(_.ratio)
    val price = field.scaledFloat(_.price, scalingFactor = 100)

final class UpdateItSpec extends OpenSearchItSpec:
  import UpdateItSpec.*

  private def updated(before: Product, change: Update[Product]): IO[Product] =
    withIndex(Products)(index => index.save(before) >> index.update(before.id, change) >> index.get(before.id).map(_.get))

  private val change = Update.of[Product]

  "An update" should {

    "set plain values" in {
      updated(quiet, change.set(_.price, BigDecimal("99.99")).set(_.status, Status.Draft).set(_.tags, List("a")).set(_.maker.name, "Zeta"))
        .asserting(_ shouldBe quiet.copy(price = BigDecimal("99.99"), status = Status.Draft, tags = List("a"), maker = quiet.maker.copy(name = "Zeta")))
    }

    "replace an object or a map instead of merging it into the old one" in {
      updated(quiet, change.set(_.attributes, Map("colour" -> "red")).set(_.maker, Shelf.Bolt))
        .asserting(_ shouldBe quiet.copy(attributes = Map("colour" -> "red"), maker = Shelf.Bolt))
    }

    "unset an optional value, also one that is not there" in {
      updated(loud, change.unset(_.description).unset(_.location).unset(_.maker.country))
        .asserting(_ shouldBe loud.copy(description = None, location = None, maker = loud.maker.copy(country = None)))
    }

    "count up and down" in {
      updated(quiet, change.increment(_.stockCount, -2).increment(_.price, BigDecimal("0.5"))).asserting { found =>
        found.stockCount shouldBe 3
        found.price shouldBe BigDecimal("130.4")
      }
    }

    "count past the numbers of an Int, in the type of the field, and never wrap around" in {
      withIndex(Counters) { index =>
        val count = Update.of[Counter]

        for
          _        <- index.save(Counter("1", Int.MaxValue.toLong, Int.MaxValue, 0.1, BigDecimal("0.1")))
          _        <- index.update("1", count.increment(_.total, 1L).increment(_.ratio, 0.5).increment(_.price, BigDecimal("0.2")))
          counted  <- index.get("1")
          overflow <- index.update("1", count.increment(_.small, 1)).attempt
          _        <- index.update("1", count.set(_.total, Long.MaxValue))
          beyond   <- index.update("1", count.increment(_.total, 1L)).attempt
          kept     <- index.get("1")
        yield
          counted shouldBe Some(Counter("1", Int.MaxValue + 1L, Int.MaxValue, 0.6, BigDecimal("0.3")))
          List(overflow, beyond).foreach(_.left.toOption.get shouldBe an[OpenSearchError.InvalidRequest])
          kept.map(found => (found.total, found.small)) shouldBe Some((Long.MaxValue, Int.MaxValue))
      }
    }

    "remove from a list that was stored as its only value" in {
      withIndex(Products) { index =>
        val stored = HttpRequest(HttpMethod.Post, index.name, "_update", quiet.id.toString).withBody(RawJson("""{"doc":{"tags":"rare"}}"""))

        for
          _     <- index.save(quiet)
          _     <- client.execute(stored)
          _     <- index.update(quiet.id, change.remove(_.tags, "other"))
          kept  <- index.get(quiet.id)
          _     <- index.update(quiet.id, change.remove(_.tags, "rare"))
          found <- index.get(quiet.id)
        yield (kept.map(_.tags), found.map(_.tags)) shouldBe (Some(List("rare")), Some(Nil))
      }
    }

    "append to a list and remove from it" in {
      updated(quiet, change.append(_.tags, "new").remove(_.tags, "quiet")).asserting(_.tags shouldBe List("keyboard", "new"))
    }

    "run a script of one's own" in {
      updated(quiet, Update.script(Script("ctx._source.stock_count *= params.by").param("by", 3))).asserting(_.stockCount shouldBe 15)
    }

    "say that nothing changed, or that there is nothing to change" in {
      withIndex(Products) { index =>
        for
          _       <- index.save(quiet)
          same    <- index.update(quiet.id, change.set(_.stockCount, quiet.stockCount))
          missing <- index.update(mouse.id, change.set(_.stockCount, 1)).attempt
        yield
          same.outcome shouldBe WriteOutcome.Unchanged
          missing.left.toOption.get shouldBe an[OpenSearchError.DocumentMissing]
      }
    }

    "fall back to inserting the document" in {
      withIndex(Products) { index =>
        val restock = change.increment(_.stockCount, 10)

        for
          first  <- index.upsert(quiet, restock)
          second <- index.upsert(quiet, restock)
          found  <- index.get(quiet.id)
        yield
          (first.outcome, second.outcome) shouldBe (WriteOutcome.Created, WriteOutcome.Updated)
          found.map(_.stockCount) shouldBe Some(15)
      }
    }

    "keep every one of as many concurrent increments as the server retries for" in {
      withIndex(Products) { index =>
        val increments = List.fill(4)(index.update(quiet.id, change.increment(_.stockCount, 1)))
        (index.save(quiet) >> IO.parSequenceN(4)(increments) >> index.get(quiet.id)).asserting(_.map(_.stockCount) shouldBe Some(quiet.stockCount + 4))
      }
    }
  }

  "A change by query" should {

    "reach every document that matches and no other" in {
      withIndex(Products) { index =>
        for
          _       <- index.saveAll(Shelf.all)
          changed <- index.updateAll(Products.tags === "keyboard", change.set(_.stockCount, 0).append(_.tags, "sale"))
          found   <- index.getMany(Shelf.all.map(_.id))
          deleted <- index.deleteAll(Products.status === Status.Draft)
          left    <- index.count
        yield
          (changed.total, changed.updated) shouldBe (2L, 2L)
          found(quiet.id) shouldBe quiet.copy(stockCount = 0, tags = quiet.tags :+ "sale")
          found(mouse.id) shouldBe mouse
          (deleted.deleted, left) shouldBe (1L, 3L)
          display.status shouldBe Status.Draft
      }
    }

    "give every document its own copy of a value it goes on to change" in {
      withIndex(Products) { index =>
        val restarted = change.set(_.tags, List("a")).append(_.tags, "b").set(_.maker, Shelf.Bolt).set(_.maker.country, Some("SE"))

        for
          _     <- index.saveAll(Shelf.all)
          _     <- index.updateAll(Query.all, restarted)
          found <- index.getMany(Shelf.all.map(_.id))
        yield
          found.values.map(_.tags).toSet shouldBe Set(List("a", "b"))
          found.values.map(_.maker).toSet shouldBe Set(Shelf.Bolt.copy(country = Some("SE")))
      }
    }

    "say how much was done when a part of it failed" in {
      withIndex(Products) { index =>
        val spoiling = Update.script[Product](Script("if (ctx._source.stock_count == 0) { ctx._source.price = 'none' } else { ctx._source.stock_count += 1 }"))

        for
          _      <- index.saveAll(Shelf.all)
          failed <- index.updateAll(Query.all, spoiling).attempt
          found  <- index.getMany(Shelf.all.map(_.id))
        yield
          val error = failed.left.toOption.get.asInstanceOf[OpenSearchError.ByQueryFailed]
          (error.result.total, error.result.updated) shouldBe (4L, 3L)
          error.failures.map(_.status) shouldBe Vector(400)
          found(quiet.id).stockCount shouldBe quiet.stockCount + 1
          found(loud.id) shouldBe loud
      }
    }
  }
