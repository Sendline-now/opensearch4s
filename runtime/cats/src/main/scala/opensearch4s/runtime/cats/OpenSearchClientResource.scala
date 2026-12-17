package opensearch4s.runtime.cats

import cats.effect.kernel.{Async, Resource}

import opensearch4s.http.HttpBackend
import opensearch4s.{ClientSettings, OpenSearchClient}

import CatsInstances.given

object OpenSearchClientResource:

  def apply[F[*]](settings: ClientSettings)(using F: Async[F]): Resource[F, OpenSearchClient[F, CatsStream[F]]] =
    Resource.make(OpenSearchClient[F, CatsStream[F]](settings))(_.close)

  def fromBackend[F[*]](settings: ClientSettings, backend: HttpBackend)(using F: Async[F]): Resource[F, OpenSearchClient[F, CatsStream[F]]] =
    Resource.make(F.delay(OpenSearchClient.fromBackend[F, CatsStream[F]](settings, backend)))(_.close)
