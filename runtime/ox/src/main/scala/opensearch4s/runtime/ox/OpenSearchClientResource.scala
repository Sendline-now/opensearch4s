package opensearch4s.runtime.ox

import ox.useInScope

import opensearch4s.http.HttpBackend
import opensearch4s.{ClientSettings, OpenSearchClient}

import OxInstances.given

object OpenSearchClientResource:

  def apply(settings: ClientSettings): Direct[OpenSearchClient[Direct, DirectFlow]] =
    useInScope[OpenSearchClient[Direct, DirectFlow]](OpenSearchClient[Direct, DirectFlow](settings))(_.close)

  def fromBackend(settings: ClientSettings, backend: HttpBackend): Direct[OpenSearchClient[Direct, DirectFlow]] =
    useInScope(OpenSearchClient.fromBackend[Direct, DirectFlow](settings, backend))(_.close)
