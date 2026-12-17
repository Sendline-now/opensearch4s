package opensearch4s.runtime.zio

import zio.{Scope, Task, ZIO, ZLayer}

import opensearch4s.http.HttpBackend
import opensearch4s.{ClientSettings, OpenSearchClient}

import ZioInstances.given

object OpenSearchClientResource:

  def apply(settings: ClientSettings): ZIO[Scope, Throwable, OpenSearchClient[Task, ZioStream]] =
    ZIO.acquireRelease(OpenSearchClient[Task, ZioStream](settings))(_.close.orDie)

  def fromBackend(settings: ClientSettings, backend: HttpBackend): ZIO[Scope, Throwable, OpenSearchClient[Task, ZioStream]] =
    ZIO.acquireRelease(ZIO.attempt(OpenSearchClient.fromBackend[Task, ZioStream](settings, backend)))(_.close.orDie)

  def layer(settings: ClientSettings): ZLayer[Any, Throwable, OpenSearchClient[Task, ZioStream]] = ZLayer.scoped(apply(settings))
