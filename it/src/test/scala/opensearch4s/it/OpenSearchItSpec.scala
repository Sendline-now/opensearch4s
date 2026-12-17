package opensearch4s.it

import java.util.UUID

import cats.effect.IO
import org.scalatest.BeforeAndAfterAll
import org.scalatest.wordspec.AsyncWordSpec
import org.scalatest.matchers.should.Matchers
import cats.effect.testing.scalatest.AsyncIOSpec

import opensearch4s.runtime.cats.{CatsStream, OpenSearchClientResource}
import opensearch4s.{IndexDefinition, OpenSearchClient, OpenSearchIndex, Refresh}

abstract class OpenSearchItSpec extends AsyncWordSpec, AsyncIOSpec, Matchers, BeforeAndAfterAll:
  type Client       = OpenSearchClient[IO, CatsStream[IO]]
  type Table[A, Id] = OpenSearchIndex[IO, CatsStream[IO], A, Id]

  private lazy val (opened, closing) = OpenSearchClientResource[IO](OpenSearchServer.settings).allocated.unsafeRunSync()

  protected def client: Client = opened

  protected def freshName(): String = s"it-${UUID.randomUUID}"

  protected def withIndex[A, Id, B](definition: IndexDefinition[A, Id])(use: Table[A, Id] => IO[B]): IO[B] =
    val index = client.index(definition).named(freshName()).withRefresh(Refresh.Immediate)
    index.create.bracket(_ => use(index))(_ => index.dropIfExists.void)

  override def afterAll(): Unit =
    closing.unsafeRunSync()
    super.afterAll()
