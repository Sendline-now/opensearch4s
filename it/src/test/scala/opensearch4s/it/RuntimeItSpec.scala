package opensearch4s.it

import java.util.UUID

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.Catalogue.{Product, Products}
import opensearch4s.{Effect, OpenSearchClient, OpenSearchError, Refresh, StreamBridge, Streamable}

abstract class RuntimeItSpec extends AnyWordSpec, Matchers:

  protected def behaves[F[*], S[*]](name: String)(run: [A] => F[A] => A, collect: S[Product] => F[List[Product]], streamOf: List[Product] => S[Product])(using
      F: Effect[F],
      bridge: StreamBridge[F, S],
      products: Streamable[S, Product],
  ): Unit =
    s"The $name runtime" should {
      "write, read and stream against a real server, and raise its errors" in {
        val client = run(OpenSearchClient[F, S](OpenSearchServer.settings))
        val index  = client.index(Products).named(s"it-${UUID.randomUUID}").withRefresh(Refresh.WaitFor)
        val many   = List.tabulate(250)(number => Shelf.mouse.copy(id = Shelf.id(number.toLong), stockCount = number))

        try
          run(index.create)
          run(index.saveStream(streamOf(many), chunkSize = 100)) shouldBe 250
          run(collect(index.search.sort(Products.stockCount.asc).batchSize(60).stream)) shouldBe many
          run(index.get(Shelf.id(7))) shouldBe Some(many(7))
          an[OpenSearchError.VersionConflict] should be thrownBy run(index.insert(many.head))
          run(F.attempt(index.named("it-absent").count)).left.toOption.get shouldBe an[OpenSearchError.IndexNotFound]
        finally
          run(index.dropIfExists): Unit
          run(client.close)
      }
    }
