package opensearch4s.it

import scala.concurrent.duration.DurationInt

import cats.effect.IO

import opensearch4s.json.RawJson
import opensearch4s.http.{HttpMethod, HttpRequest}
import opensearch4s.search.{Cursor, Highlight, Total}
import opensearch4s.it.Shelf.{display, loud, mouse, quiet}
import opensearch4s.Catalogue.{Makers, Product, Products, Reviews}
import opensearch4s.{OpenSearchError, Query, Script, Sku, Sort, SortMode, Update}

import opensearch4s.runtime.cats.CatsInstances.given

object SearchItSpec:
  final case class Card(title: String, price: BigDecimal)

final class SearchItSpec extends OpenSearchItSpec:
  import SearchItSpec.Card

  private lazy val (index, dropping) =
    val shared = client.index(Products).named(freshName())
    (shared.create >> shared.saveAll(Shelf.all) >> shared.refresh).unsafeRunSync()
    (shared, shared.drop)

  override def afterAll(): Unit =
    dropping.unsafeRunSync()
    super.afterAll()

  private val byPrice = Products.price.asc

  private def openScrolls: IO[Int] =
    client.execute(HttpRequest(HttpMethod.Get, "_nodes", "stats", "indices", "search")).map { response =>
      """"scroll_current":(\d+)""".r.findAllMatchIn(response.text).map(_.group(1).toInt).max
    }

  "A search" should {

    "sort by a field, by distance, by an inner field and by a nested one" in {
      for
        prices   <- index.search.sort(byPrice).documents
        distance <- index.search(Products.location.isPresent).sort(Products.location.nearestTo(Shelf.Munich)).documents
        founded  <- index.search.sort((Products.maker / Makers.founded).desc, byPrice).documents
        stars    <- index.search(Products.reviews.isPresent).sort(Products.reviews.sort(Reviews.stars.asc, SortMode.Min)).documents
        missing  <- index.search.sort((Products.maker / Makers.country).asc.withMissingFirst, Products.titleRaw.asc).documents
      yield
        prices shouldBe List(mouse, loud, quiet, display)
        distance.head shouldBe mouse
        founded shouldBe List(mouse, display, loud, quiet)
        stars shouldBe List(quiet, loud)
        missing shouldBe List(display, mouse, loud, quiet)
    }

    "page by offset and by cursor, which survives being a string" in {
      val pages = index.search.sort(byPrice, Products.releasedAt.desc, Products.titleRaw.asc).limit(3)

      for
        first  <- pages.run
        token   = first.nextCursor.map(_.token).get
        second <- pages.after(Cursor.parse(token).toOption).run
        skip   <- pages.skip(3).documents
      yield
        first.documents shouldBe List(mouse, loud, quiet)
        second.documents shouldBe List(display)
        skip shouldBe List(display)
    }

    "count what matches, exactly, roughly or not at all" in {
      for
        counted <- index.search(Products.inStock.isTrue).count
        exact   <- index.search.countingAll.limit(0).run
        none    <- index.search.withoutTotal.run
      yield
        counted shouldBe 3
        exact.total shouldBe Some(Total(4, isExact = true))
        exact.documents shouldBe Nil
        none.total shouldBe None
    }

    "read only the fields it is asked for" in {
      for
        tuples <- index.search.sort(byPrice).limit(1).selectAs[(title: String, sku: Sku)].documents
        cards  <- index.search.sort(byPrice).limit(2).selectAs[Card].documents
      yield
        tuples.map(_.title) shouldBe List("Wireless mouse")
        tuples.map(_.sku) shouldBe List(Sku("MS*1"))
        cards shouldBe List(Card("Wireless mouse", BigDecimal("39.99")), Card("Loud mechanical keyboard", BigDecimal("79.5")))
    }

    "highlight what matched" in {
      index.search(Products.title.matches("keyboards")).highlight(Highlight.of(Products.title).withTags("<b>", "</b>").withWholeField).run.asserting {
        _.hits.map(_.highlight(Products.title)).toSet shouldBe Set(List("Quiet mechanical <b>keyboard</b>"), List("Loud mechanical <b>keyboard</b>"))
      }
    }

    "escape the markup of a highlighted text, though not its own" in {
      withIndex(Products) { own =>
        own.save(quiet.copy(title = "<i>quiet</i> keyboard")) >> own
          .search(Products.title.matches("keyboard"))
          .highlight(Highlight.of(Products.title).withTags("<b>", "</b>").withWholeField.escapingHtml)
          .run
          .asserting(_.hits.head.highlight(Products.title) shouldBe List("&lt;i&gt;quiet&lt;&#x2F;i&gt; <b>keyboard</b>"))
      }
    }

    "hand out versions that a replace accepts, names of matched queries, and scores" in {
      withIndex(Products) { own =>
        for
          _        <- own.save(quiet)
          result   <- own.search(Products.title.matches("quiet").named("title")).withVersions.run
          hit       = result.hits.head
          replaced <- own.replace(hit.versioned.get.map(_.copy(stockCount = 1))).attempt
          none     <- own.search(Products.title.matches("quiet")).minScore(1000).documents
        yield
          hit.matchedQueries shouldBe List("title")
          hit.score.get should be > 0.0
          replaced.isRight shouldBe true
          none shouldBe Nil
      }
    }

    "count only what reaches the score it asks for, as the search does" in {
      val scored = index.search(Products.title.matches("quiet keyboard")).countingAll

      for
        page    <- scored.run
        bar      = page.hits.map(_.score.get).max
        best    <- scored.minScore(bar).run
        counted <- scored.minScore(bar).count
      yield
        page.hits should have size 2
        best.total.map(_.value) shouldBe Some(1L)
        counted shouldBe 1
    }

    "filter the hits and leave the aggregations as they were" in {
      index.search.postFilter(Products.inStock.isFalse).aggregate((stock = Products.inStock.terms)).run.asserting { result =>
        result.documents shouldBe List(loud)
        result.aggs.stock.counts shouldBe List((true, 3L), (false, 1L))
      }
    }

    "take any key of OpenSearch, and hand over the answer to it" in {
      val suggest = RawJson("""{"spelling":{"text":"keybord","term":{"field":"title","analyzer":"standard"}}}""")

      for
        collapsed <- index.search.sort(byPrice).withRaw("collapse", RawJson("""{"field":"maker.name"}""")).run
        suggested <- index.search.withRaw("suggest", suggest).limit(0).run
      yield
        collapsed.documents shouldBe List(mouse, loud)
        collapsed.hits.map(_.raw("fields").as[Map[String, List[String]]]) shouldBe List(Map("maker.name" -> List("Bolt")), Map("maker.name" -> List("ACME")))
        suggested.raw("suggest").text should include("keyboard")
    }

    "find by an attribute nobody declared" in {
      index.search(Products.attributes.keyword("layout.keyword") === "iso").count.asserting(_ shouldBe 2)
    }

    "give the first document or none" in {
      IO.both(index.search.sort(byPrice).first, index.search(Query.none).first).asserting(_ shouldBe (Some(mouse), None))
    }
  }

  "A stream" should {

    "leave no scroll open when a document of the first page does not fit" in {
      withIndex(Products) { own =>
        for
          _      <- own.saveAll(Shelf.all)
          _      <- own.update(mouse.id, Update.script(Script("ctx._source.remove('title')")))
          failed <- own.search.batchSize(4).stream.compile.drain.attempt
          open   <- openScrolls
        yield
          failed.left.toOption.get shouldBe an[OpenSearchError.DecodingFailed]
          open shouldBe 0
      }
    }

    "go through an index many pages long and leave no scroll open" in {
      withIndex(Products) { own =>
        val many = List.tabulate(1050)(number => mouse.copy(id = Shelf.id(number.toLong), stockCount = number))

        for
          _       <- own.saveAll(many)
          sorted  <- own.search.sort(Products.stockCount.asc).batchSize(100).stream.map(_.stockCount).compile.toList
          some    <- own.search(Products.stockCount.gte(1000)).batchSize(20).stream.compile.count
          limited <- own.search.sort(Products.stockCount.asc).skip(150).limit(250).batchSize(100).stream.map(_.stockCount).compile.toList
          taken   <- own.search.sort(Sort.byIndexOrder).batchSize(10).stream.take(15).compile.count
          titles  <- own.search.selectAs[(stockCount: Int, title: String)].batchSize(500).stream.map(_.stockCount).compile.toList
          open    <- openScrolls
        yield
          sorted shouldBe List.range(0, 1050)
          some shouldBe 50
          limited shouldBe List.range(150, 400)
          taken shouldBe 15
          titles.toSet should have size 1050
          open shouldBe 0
      }
    }

    "leave no scroll open when readers give up at any moment" in {
      withIndex(Products) { own =>
        val reading = own.search.batchSize(1).stream.compile.drain

        for
          _    <- own.saveAll(Shelf.all)
          _    <- IO.parTraverseN(32)(List.range(0, 1500))(round => reading.timeoutTo((200 + round % 60 * 200).micros, IO.unit))
          open <- openScrolls.delayBy(200.millis).iterateUntil(_ == 0).timeoutTo(10.seconds, openScrolls)
        yield open shouldBe 0
      }
    }
  }

  "A document the model does not fit" should {

    "fail with the path of the value and leave the server's answer out of the result" in {
      withIndex(Products) { own =>
        for
          _      <- client.execute(
                      HttpRequest(HttpMethod.Put, own.name, "_doc", "x").withParam("refresh", "true").withBody(RawJson("""{"title":"only a title"}"""))
                    )
          failed <- own.search.documents.attempt
        yield
          failed.left.toOption.get shouldBe an[opensearch4s.OpenSearchError.DecodingFailed]
          failed.left.toOption.get.getMessage should include("hits.hits.0._source.id: the field is missing")
      }
    }

    "not keep the others from being read, when it is asked for as a Left or as it is stored" in {
      withIndex(Products) { own =>
        for
          _      <- own.saveAll(Shelf.all)
          _      <- own.update(mouse.id, Update.script(Script("ctx._source.remove('title')")))
          read   <- own.search.batchSize(2).withDecodingErrors.stream.compile.toList
          stored <- own.search.batchSize(2).withRawDocuments.stream.compile.toList
        yield
          read.collect { case Right(product) => product }.toSet shouldBe Set(quiet, loud, display)
          read.collect { case Left(error) => error.path } shouldBe List(List("title"))
          stored should have size 4
      }
    }
  }
