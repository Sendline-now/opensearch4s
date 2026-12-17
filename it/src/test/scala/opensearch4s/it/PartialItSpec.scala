package opensearch4s.it

import cats.effect.IO

import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.{Index, IndexSettings, OpenSearchError, Query, Update}

import opensearch4s.runtime.cats.CatsInstances.given

object PartialItSpec:
  final case class Item(id: Int, kind: String) derives JsonCodec

  object Items extends Index[Item, Int]("items", _.id):
    val id   = field.number(_.id)
    val kind = field.keyword(_.kind)

    override def indexSettings: IndexSettings = IndexSettings.Default.withShards(3).withReplicas(0)

  def failingOn(condition: String): Query[Item] =
    Query.raw(RawJson(s"""{"script":{"script":"if ($condition) { throw new IllegalArgumentException('boom') } return true"}}"""))

final class PartialItSpec extends OpenSearchItSpec:
  import PartialItSpec.*

  "A shard that fails" should {

    "make the request fail with PartialResults, whichever way the index is read" in {
      withIndex(Items) { items =>
        val one = failingOn("doc['id'].value == 7")

        for
          _        <- items.saveAll(List.tabulate(100)(Item(_, "a")))
          searched <- items.search(one).run.attempt
          counted  <- items.search(one).count.attempt
          streamed <- items.search(one).batchSize(5).stream.compile.drain.attempt
          deleted  <- items.deleteAll(one).attempt
          updated  <- items.updateAll(one, Update.of[Item].set(_.kind, "b")).attempt
          left     <- items.count
        yield
          List(searched, counted, streamed, deleted, updated).foreach { answer =>
            val failed = answer.left.toOption.get
            failed shouldBe an[OpenSearchError.PartialResults]
            failed.getMessage should include("boom")
          }
          left shouldBe 100
      }
    }

    "leave the rest of the documents to a reader that allows it" in {
      withIndex(Items) { items =>
        val one = failingOn("doc['id'].value == 7")

        for
          _       <- items.saveAll(List.tabulate(100)(Item(_, "a")))
          page    <- items.search(one).allowPartialResults.limit(100).run
          counted <- items.search(one).allowPartialResults.count
        yield
          page.isPartial shouldBe true
          page.hits.size should (be > 0 and be < 100)
          counted shouldBe page.hits.size
      }
    }

    "be told from a query that no shard can answer" in {
      withIndex(Items) { items =>
        items.saveAll(List.tabulate(100)(Item(_, "a"))) >> items
          .search(failingOn("true"))
          .run
          .attempt
          .asserting(_.left.toOption.get shouldBe an[OpenSearchError.InvalidRequest])
      }
    }
  }
