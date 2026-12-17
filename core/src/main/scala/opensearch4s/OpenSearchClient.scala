package opensearch4s

import opensearch4s.results.{ClusterHealth, ClusterInfo}
import opensearch4s.internal.{Dispatcher, OpenSearchClientImpl}
import opensearch4s.http.{HttpBackend, HttpRequest, HttpResponse, JdkHttpBackend}

trait OpenSearchClient[F[*], S[*]]:
  def index[A, Id](definition: IndexDefinition[A, Id]): OpenSearchIndex[F, S, A, Id]

  def info: F[ClusterInfo]
  def health: F[ClusterHealth]
  def ping: F[Boolean]

  def updateAliases(actions: AliasAction*): F[Unit]
  def indexesBehind(alias: String): F[List[String]]

  def execute(request: HttpRequest): F[HttpResponse]

  def close: F[Unit]

object OpenSearchClient:
  def apply[F[*], S[*]](settings: ClientSettings)(using F: Effect[F], bridge: StreamBridge[F, S]): F[OpenSearchClient[F, S]] =
    F.delay(fromBackend(settings, JdkHttpBackend(settings)))

  def fromBackend[F[*], S[*]](settings: ClientSettings, backend: HttpBackend)(using F: Effect[F], bridge: StreamBridge[F, S]): OpenSearchClient[F, S] =
    OpenSearchClientImpl(Dispatcher(settings, backend))
