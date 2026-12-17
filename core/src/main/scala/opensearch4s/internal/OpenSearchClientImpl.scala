package opensearch4s.internal

import opensearch4s.internal.JsonOut.*
import opensearch4s.json.{JsonCodec, RawJson}
import opensearch4s.results.{ClusterHealth, ClusterInfo}
import opensearch4s.http.{HttpMethod, HttpRequest, HttpResponse, Repeat}
import opensearch4s.{AliasAction, Effect, IndexDefinition, OpenSearchClient, OpenSearchError, OpenSearchIndex, StreamBridge}

private[opensearch4s] final class OpenSearchClientImpl[F[*], S[*]](dispatcher: Dispatcher[F])(using F: Effect[F], bridge: StreamBridge[F, S])
    extends OpenSearchClient[F, S]:
  private val calls = Calls(dispatcher)

  def index[A, Id](definition: IndexDefinition[A, Id]): OpenSearchIndex[F, S, A, Id] =
    OpenSearchIndexImpl(calls, definition, IndexTarget(definition.indexName), dispatcher.bulkLimits)

  def info: F[ClusterInfo] = calls.decode(HttpRequest(HttpMethod.Get))

  def health: F[ClusterHealth] = calls.decode(HttpRequest(HttpMethod.Get, "_cluster", "health"))

  def ping: F[Boolean] =
    val answered = calls.respond(HttpRequest(HttpMethod.Head)) { (_, response) =>
      if response.isSuccess then true
      else if OpenSearchClientImpl.Outage(response.status) then false
      else throw Calls.rejection(response)
    }

    calls.recover(answered) { case _: (OpenSearchError.Unreachable | OpenSearchError.ConnectionLost | OpenSearchError.Timeout) => F.pure(false) }
  end ping

  def updateAliases(actions: AliasAction*): F[Unit] =
    calls.acknowledged(
      HttpRequest(HttpMethod.Post, "_aliases").withRepeat(Repeat.WhenRefused).writing { out =>
        out.obj {
          out.arr("actions") {
            actions.foreach { action =>
              out.obj {
                action match
                  case AliasAction.Add(index, alias, isWriteIndex) =>
                    out.obj("add") {
                      out.field("index", index)
                      out.field("alias", alias)
                      if isWriteIndex then out.field("is_write_index", true)
                    }

                  case AliasAction.Remove(index, alias) =>
                    out.obj("remove") {
                      out.field("index", index)
                      out.field("alias", alias)
                      out.field("must_exist", true)
                    }

                  case AliasAction.RemoveIndex(index) => out.obj("remove_index")(out.field("index", index))
              }
            }
          }
        }
      }
    )

  def indexesBehind(alias: String): F[List[String]] =
    calls.respond(HttpRequest(HttpMethod.Get, "_alias", alias)) { (request, response) =>
      if response.status == 404 && response.text.contains("alias [") then Nil
      else if response.isSuccess then Calls.decoded(request, response)(OpenSearchClientImpl.ByName.decode).keys.toList.sorted
      else throw Calls.rejection(response)
    }

  def execute(request: HttpRequest): F[HttpResponse] = calls.raw(request)

  def close: F[Unit] = calls.close

private[opensearch4s] object OpenSearchClientImpl:
  private val Outage = Set(502, 503, 504)

  val ByName: JsonCodec[Map[String, RawJson]] = JsonCodec[Map[String, RawJson]]
