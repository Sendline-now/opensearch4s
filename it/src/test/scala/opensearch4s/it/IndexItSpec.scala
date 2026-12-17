package opensearch4s.it

import cats.effect.IO

import opensearch4s.json.RawJson
import opensearch4s.Catalogue.{Product, Products}
import opensearch4s.http.{HttpMethod, HttpRequest}
import opensearch4s.{AliasAction, BulkCommand, IndexSettings, OpenSearchError, Update}

final class IndexItSpec extends OpenSearchItSpec:

  "An index definition" should {

    "be accepted by the server, which then reports the same mapping back" in {
      withIndex(Products) { index =>
        client.execute(HttpRequest(HttpMethod.Get, index.name, "_mapping")).asserting { response =>
          val served = RawJson(response.text).as[Map[String, Map[String, RawJson]]]
          val fields = served(index.name)("mappings").as[Map[String, RawJson]].apply("properties").as[Map[String, RawJson]]

          fields.keySet shouldBe Set(
            "id",
            "sku",
            "title",
            "descr",
            "status",
            "price",
            "stock_count",
            "in_stock",
            "tags",
            "maker",
            "reviews",
            "location",
            "embedding",
            "released_at",
            "attributes",
          )
          fields("price").text should include("scaled_float")
          fields("title").text should include(""""raw":{"type":"keyword"}""")
        }
      }
    }

    "be put on an index that already has it, without a change" in {
      withIndex(Products) { index =>
        (index.updateMapping >> index.mappingDifferences).asserting(_ shouldBe Nil)
      }
    }

    "not be taken for the mapping of an index that a write made before it" in {
      val index = client.index(Products).named(freshName())

      val steps =
        for
          _       <- index.save(Shelf.quiet)
          refused <- index.createIfAbsent.attempt
        yield
          val failed = refused.left.toOption.get.asInstanceOf[OpenSearchError.MappingMismatch]
          val served = failed.differences.map(difference => difference.path -> difference.served).toMap
          served("status") shouldBe Some("text")
          served("reviews") shouldBe Some("object")
          served("embedding") shouldBe Some("float")

      steps.guarantee(index.dropIfExists.void)
    }

    "be compared with every index behind an alias" in {
      val alias = freshName()

      withIndex(Products) { good =>
        val guessed = good.named(freshName())

        val steps =
          for
            _     <- guessed.save(Shelf.quiet)
            _     <- client.updateAliases(AliasAction.Add(good.name, alias), AliasAction.Add(guessed.name, alias))
            found <- good.named(alias).mappingDifferences
          yield found.map(_.index).toSet shouldBe Set(guessed.name)

        steps.guarantee(guessed.dropIfExists.void)
      }
    }

    "keep a document with a field nobody declared out of a strict index" in {
      withIndex(Products) { index =>
        client
          .execute(HttpRequest(HttpMethod.Post, index.name, "_doc").withBody(RawJson("""{"colour":"red"}""")))
          .asserting { response =>
            response.status shouldBe 400
            response.text should include("strict_dynamic_mapping_exception")
          }
      }
    }
  }

  "An index" should {

    "be created once, and dropped once" in {
      val index = client.index(Products).named(freshName())

      val steps =
        for
          before  <- index.exists
          created <- index.createIfAbsent
          again   <- index.createIfAbsent
          after   <- index.exists
          refused <- index.create.attempt
          dropped <- index.dropIfExists
          gone    <- index.dropIfExists
          missing <- index.drop.attempt
        yield
          (before, created, again, after, dropped, gone) shouldBe (false, true, false, true, true, false)
          refused.left.toOption.get shouldBe an[OpenSearchError.IndexAlreadyExists]
          missing.left.toOption.get shouldBe an[OpenSearchError.IndexNotFound]

      steps.guarantee(index.dropIfExists.void)
    }

    "not be made by a write that requires an alias" in {
      val index = client.index(Products).named(freshName()).requiringAlias

      for
        saved    <- index.save(Shelf.quiet).attempt
        inserted <- index.insert(Shelf.quiet).attempt
        upserted <- index.upsert(Shelf.quiet, Update.of[Product].set(_.stockCount, 1)).attempt
        bulk     <- index.attemptBulk(List(BulkCommand.Save(Shelf.quiet), BulkCommand.Delete(Shelf.quiet.id)))
        exists   <- index.exists
      yield
        List(saved, inserted, upserted).foreach(_.left.toOption.get shouldBe an[OpenSearchError.IndexNotFound])
        bulk.failures.map(_.error.kind).distinct shouldBe Vector("index_not_found_exception")
        bulk.failures should have size 2
        exists shouldBe false
    }

    "take other settings while it is open" in {
      withIndex(Products) { index =>
        for
          _       <- index.updateSettings(IndexSettings.Default.withoutRefresh)
          _       <- client.index(Products).named(index.name).save(Shelf.quiet)
          hidden  <- index.count
          _       <- index.refresh
          seen    <- index.count
          refused <- index.updateSettings(IndexSettings.Default.withShards(2)).attempt
        yield
          (hidden, seen) shouldBe (0L, 1L)
          refused.left.toOption.get shouldBe an[OpenSearchError.InvalidRequest]
      }
    }

    "be swapped behind an alias in one step" in {
      val alias = freshName()

      withIndex(Products) { first =>
        withIndex(Products) { second =>
          for
            _      <- client.updateAliases(AliasAction.Add(first.name, alias))
            _      <- first.named(alias).save(Shelf.quiet)
            before <- client.indexesBehind(alias)
            _      <- client.updateAliases(AliasAction.Remove(first.name, alias), AliasAction.Add(second.name, alias, isWriteIndex = true))
            after  <- client.indexesBehind(alias)
            seen   <- second.named(alias).count
            none   <- client.indexesBehind(freshName())
          yield (before, after, seen, none) shouldBe (List(first.name), List(second.name), 0L, Nil)
        }
      }
    }
  }

  "A client" should {

    "tell what it is connected to" in {
      for
        info   <- client.info
        health <- client.health
        ping   <- client.ping
      yield
        note(s"OpenSearch ${info.version.number}")
        info.version.distribution shouldBe Some("opensearch")
        health.numberOfNodes shouldBe 1
        ping shouldBe true
    }

    "say that a server is not there rather than fail a ping" in {
      opensearch4s.runtime.cats
        .OpenSearchClientResource[IO](opensearch4s.ClientSettings.of("http://localhost:1").withRetryPolicy(opensearch4s.http.RetryPolicy.Never))
        .use(absent => IO.both(absent.ping, absent.info.attempt))
        .asserting { (ping, info) =>
          ping shouldBe false
          info.left.toOption.get shouldBe an[OpenSearchError.Unreachable]
        }
    }
  }
