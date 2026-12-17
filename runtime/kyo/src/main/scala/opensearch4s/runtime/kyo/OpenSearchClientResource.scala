package opensearch4s.runtime.kyo

import kyo.{<, Abort, Async, Scope, Sync}

import opensearch4s.http.HttpBackend
import opensearch4s.{ClientSettings, OpenSearchClient}

import KyoInstances.given

object OpenSearchClientResource:

  def apply(settings: ClientSettings): OpenSearchClient[KIO, KStream] < (Scope & Async & Abort[Throwable]) =
    Scope.acquireRelease(OpenSearchClient[KIO, KStream](settings))(_.close)

  def fromBackend(settings: ClientSettings, backend: HttpBackend): OpenSearchClient[KIO, KStream] < (Scope & Async & Abort[Throwable]) =
    Scope.acquireRelease(Sync.defer(OpenSearchClient.fromBackend[KIO, KStream](settings, backend)))(_.close)
