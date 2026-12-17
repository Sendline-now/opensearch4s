package opensearch4s.internal

import java.util.concurrent.TimeUnit

import scala.util.Try
import scala.concurrent.duration.FiniteDuration

import opensearch4s.json.RawJson
import opensearch4s.internal.JsonOut.*
import opensearch4s.search.SearchQuery
import opensearch4s.http.{HttpMethod, HttpRequest}
import opensearch4s.aggregations.{NoAggs, SubAggs}
import opensearch4s.results.{BulkResult, ByQueryResult, DocumentVersion, MappingDifference, Versioned, WriteOutcome, Written}
import opensearch4s.{BulkCommand, Effect, IndexDefinition, IndexSettings, OpenSearchError, OpenSearchIndex, Query, Refresh, StreamBridge, Streamable, Update}

private[opensearch4s] final class OpenSearchIndexImpl[F[*], S[*], A, Id](
    calls: Calls[F],
    val definition: IndexDefinition[A, Id],
    target: IndexTarget,
    bulkLimits: BulkLimits
)(using
    F: Effect[F],
    bridge: StreamBridge[F, S],
) extends OpenSearchIndex[F, S, A, Id]:
  import definition.{fieldsCodec, idText}

  def name: String = target.name

  def named(name: String): OpenSearchIndex[F, S, A, Id]                  = at(target.copy(name = IndexDefinition.checkedName(name)))
  def withRefresh(refresh: Refresh): OpenSearchIndex[F, S, A, Id]        = at(target.copy(refresh = Some(refresh)))
  def withRouting(routing: String): OpenSearchIndex[F, S, A, Id]         = at(target.copy(routing = Some(routing)))
  def withTimeout(timeout: FiniteDuration): OpenSearchIndex[F, S, A, Id] = at(target.copy(timeout = Some(timeout)))
  def withPipeline(name: String): OpenSearchIndex[F, S, A, Id]           = at(target.copy(pipeline = Some(name)))
  def withConflictRetries(count: Int): OpenSearchIndex[F, S, A, Id]      =
    require(count >= 0, s"a number of retries is not negative: $count")
    at(target.copy(conflictRetries = count))

  def requiringAlias: OpenSearchIndex[F, S, A, Id] = at(target.copy(requireAlias = true))

  private def at(changed: IndexTarget): OpenSearchIndex[F, S, A, Id] = OpenSearchIndexImpl(calls, definition, changed, bulkLimits)

  def create: F[Unit] = calls.acknowledged(target.admin(HttpMethod.Put).withBody(definition.indexBody))

  def createIfAbsent: F[Boolean] =
    F.flatMap(exists) {
      case true  => found
      case false => calls.recover(F.map(create)(_ => true)) { case _: OpenSearchError.IndexAlreadyExists => found }
    }

  private def found: F[Boolean] =
    F.flatMap(mappingDifferences) { differences =>
      val permanent = differences.filter(_.isPermanent)
      if permanent.isEmpty then F.pure(false) else F.raiseError(OpenSearchError.MappingMismatch(permanent))
    }

  def mappingDifferences: F[List[MappingDifference]] =
    calls.read(target.admin(HttpMethod.Get, "_mapping"))(in => MappingComparison.of(definition.mappingNodes, RawJson.codec.decode(in)))

  def updateMapping: F[Unit] = calls.acknowledged(target.admin(HttpMethod.Put, "_mapping").withBody(definition.indexMapping))

  def updateSettings(settings: IndexSettings): F[Unit] = calls.acknowledged(target.admin(HttpMethod.Put, "_settings").writing(settings.writeChange))

  def drop: F[Unit] =
    calls.acknowledged {
      require(OpenSearchIndexImpl.isOneIndex(name), s"drop takes the name of one index, not '$name'")
      target.admin(HttpMethod.Delete)
    }

  def dropIfExists: F[Boolean] = calls.recover(F.map(drop)(_ => true)) { case _: OpenSearchError.IndexNotFound => F.pure(false) }

  def exists: F[Boolean] =
    calls.respond(target.admin(HttpMethod.Head)) { (_, response) =>
      if response.isSuccess then true
      else if response.status == 404 then false
      else throw Calls.rejection(response)
    }

  def refresh: F[Unit] = calls.read(target.admin(HttpMethod.Post, "_refresh"))(WriteReader.refreshed)

  def get(id: Id): F[Option[A]] = F.map(getVersioned(id))(_.map(_.document))

  def getVersioned(id: Id): F[Option[Versioned[A]]] =
    calls.respond(target.read(HttpMethod.Get, "_doc", idText(id))) { (request, response) =>
      if response.isSuccess || OpenSearchIndexImpl.isMissingDocument(response.status, response.text)
      then Calls.decoded(request, response)(WriteReader.found(_))
      else throw Calls.rejection(response)
    }

  def getMany(ids: Iterable[Id]): F[Map[Id, A]] =
    val requested = ids.toVector.distinct

    if requested.isEmpty
    then F.pure(Map.empty)
    else
      val fetched = calls.read(
        target.read(HttpMethod.Post, "_mget").writing(out => out.obj(out.strings("ids", requested.map(idText))))
      )(WriteReader.foundMany(_, requested.size))

      F.flatMap(fetched) { documents =>
        documents.collectFirst { case Left(error) => error } match
          case Some(error) => F.raiseError(OpenSearchError.rejected(error))
          case None        => F.pure(requested.zip(documents).collect { case (id, Right(Some(document))) => (id, document) }.toMap)
      }
  end getMany

  def save(document: A): F[Written] =
    write {
      definition.idOf(document) match
        case Some(id) => target.index(HttpMethod.Put, "_doc", idText(id))
        case None     => target.index(HttpMethod.Post, "_doc")
    }(document)

  def saveVersion(document: A, version: Long): F[Written] =
    write(external(version)(target.index(HttpMethod.Put, "_doc", idText(BulkWriter.knownId(definition, document)))))(document)

  private def external(version: Long)(request: HttpRequest): HttpRequest =
    request.withParam("version", version.toString).withParam("version_type", "external")

  def insert(document: A): F[Written] =
    write {
      definition.idOf(document) match
        case Some(id) => target.index(HttpMethod.Put, "_create", idText(id))
        case None     => target.index(HttpMethod.Post, "_doc")
    }(document)

  def replace(document: Versioned[A]): F[Written] =
    write(at(document.version)(target.index(HttpMethod.Put, "_doc", idText(BulkWriter.knownId(definition, document.document)))))(document.document)

  private def at(version: DocumentVersion)(request: HttpRequest): HttpRequest =
    request.withParam("if_seq_no", version.seqNo.toString).withParam("if_primary_term", version.primaryTerm.toString)

  private def write(request: => HttpRequest)(document: A): F[Written] =
    calls.read(request.writing(fieldsCodec.encode(_, document)))(WriteReader.written)

  def update(id: Id, change: Update[A]): F[Written] =
    calls.read(retrying(updating(id)).writing(out => out.obj(change.write(out))))(WriteReader.written)

  def update(id: Id, change: Update[A], expected: DocumentVersion): F[Written] =
    calls.read(at(expected)(updating(id)).writing(out => out.obj(change.write(out))))(WriteReader.written)

  def upsert(document: A, change: Update[A]): F[Written] =
    calls.read(
      retrying(updating(BulkWriter.knownId(definition, document))).writing(out => out.obj(BulkWriter.writeUpsert(out, definition, document, change)))
    )(WriteReader.written)

  private def updating(id: Id): HttpRequest = target.update("_update", idText(id))

  private def retrying(request: HttpRequest): HttpRequest = request.withParam("retry_on_conflict", target.conflictRetries.toString)

  def delete(id: Id): F[Boolean] = deleting(target.write(HttpMethod.Delete, "_doc", idText(id)))

  def delete(id: Id, expected: DocumentVersion): F[Boolean] = deleting(at(expected)(target.write(HttpMethod.Delete, "_doc", idText(id))))

  def deleteVersion(id: Id, version: Long): F[Boolean] = deleting(external(version)(target.write(HttpMethod.Delete, "_doc", idText(id))))

  private def deleting(request: => HttpRequest): F[Boolean] =
    calls.respond(request) { (request, response) =>
      if response.isSuccess || OpenSearchIndexImpl.wasAbsent(response.status, response.text)
      then Calls.decoded(request, response)(WriteReader.written).outcome == WriteOutcome.Deleted
      else throw Calls.rejection(response)
    }

  def updateAll(query: Query[A], change: Update[A]): F[ByQueryResult] =
    byQuery {
      target.writeByQuery("_update_by_query").writing { out =>
        out.obj {
          out.writeKey("query")
          QueryWriter.write(out, query, "")
          change.writeScript(out)
        }
      }
    }

  def deleteAll(query: Query[A]): F[ByQueryResult] =
    byQuery {
      target.writeByQuery("_delete_by_query").writing { out =>
        out.obj {
          out.writeKey("query")
          QueryWriter.write(out, query, "")
        }
      }
    }

  private def byQuery(request: => HttpRequest): F[ByQueryResult] =
    calls.respond(request) { (made, response) =>
      val answer =
        if response.isSuccess
        then Calls.decoded(made, response)(WriteReader.byQuery)
        else Try(Calls.decoded(made, response)(WriteReader.byQuery)).toOption.flatten

      answer match
        case None                                                                        => throw Calls.rejection(response)
        case Some(done) if done.failures.isEmpty && !done.timedOut && response.isSuccess => done.result
        case Some(done)                                                                  => throw OpenSearchError.ByQueryFailed(done.result, done.failures, done.timedOut)
    }

  def saveAll(documents: Iterable[A]): F[BulkResult] = bulk(documents.map(BulkCommand.Save(_)))

  def saveStream(documents: S[A], chunkSize: Int)(using Streamable[S, A]): F[Long] =
    bridge.foldChunks(documents, chunkSize, 0L)((done, chunk) =>
      val saved = F.handleErrorWith(saveAll(chunk))(error => F.raiseError(OpenSearchError.SaveStreamFailed(done, error)))
      F.map(saved)(result => done + result.written.size)
    )

  def bulk(commands: Iterable[BulkCommand[A, Id]]): F[BulkResult] =
    F.flatMap(attemptBulk(commands))(result => if result.isSuccess then F.pure(result) else F.raiseError(OpenSearchError.BulkFailed(result)))

  def attemptBulk(commands: Iterable[BulkCommand[A, Id]]): F[BulkResult] =
    F.suspend {
      val all = commands.toVector
      sendBulk(all, all.indices.toVector, number = 1, BulkResult.Empty)
    }

  private def sendBulk(all: Vector[BulkCommand[A, Id]], positions: Vector[Int], number: Int, done: BulkResult): F[BulkResult] =
    F.flatMap(sendParts(positions.map(all), positions, from = 0, done)) { answer =>
      val (refused, permanent) = answer.failures.partition(_.error.status == 429)

      if refused.isEmpty || number >= bulkLimits.retryPolicy.attempts
      then F.pure(answer)
      else
        F.flatMap(F.sleep(bulkLimits.retryPolicy.delayAfter(number))) { _ =>
          sendBulk(all, refused.map(_.position), number + 1, answer.copy(failures = permanent))
        }
    }
  end sendBulk

  private def sendParts(commands: Vector[BulkCommand[A, Id]], positions: Vector[Int], from: Int, done: BulkResult): F[BulkResult] =
    if from >= commands.size
    then F.pure(done)
    else
      val sent = F.suspend {
        val (body, until) = BulkWriter.write(definition, commands, from, bulkLimits.maxBytes, target.conflictRetries)
        val request       = target.index(HttpMethod.Post, "_bulk").withBody(body, HttpRequest.NewlineJson)

        F.map(calls.read(request)(WriteReader.bulk(_, positions.slice(from, until))))(answer => (answer, until))
      }

      F.flatMap(interrupting(done)(sent))((answer, until) => sendParts(commands, positions, until, done ++ answer))

  private def interrupting[T](done: BulkResult)(sent: F[T]): F[T] =
    if done.isEmpty
    then sent
    else F.handleErrorWith(sent)(error => F.raiseError(OpenSearchError.BulkInterrupted(done, error)))

  def count: F[Long] = search.count

  def search: SearchQuery[F, S, A, A, NoAggs] = search(Query.MatchAll())

  def search(query: Query[A]): SearchQuery[F, S, A, A, NoAggs] =
    SearchQueryImpl(calls, target, SearchSpec.of(query, OpenSearchIndexImpl.ScrollKeepAlive), SubAggs.empty, fieldsCodec, fieldsCodec)

private[opensearch4s] object OpenSearchIndexImpl:
  private def isOneIndex(name: String): Boolean = name != "_all" && !name.exists(symbol => symbol == '*' || symbol == ',' || symbol == '<')

  val ScrollKeepAlive: FiniteDuration = FiniteDuration(1, TimeUnit.MINUTES)

  def isMissingDocument(status: Int, body: => String): Boolean = status == 404 && body.contains("\"found\":false")

  def wasAbsent(status: Int, body: => String): Boolean = status == 404 && body.contains("\"result\":\"not_found\"")
