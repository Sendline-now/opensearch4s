package opensearch4s

import scala.concurrent.duration.FiniteDuration

import opensearch4s.search.SearchQuery
import opensearch4s.aggregations.NoAggs
import opensearch4s.results.{BulkResult, ByQueryResult, DocumentVersion, MappingDifference, Versioned, Written}

enum Refresh(private[opensearch4s] val rendered: String):
  case WaitFor   extends Refresh("wait_for")
  case Immediate extends Refresh("true")

trait OpenSearchIndex[F[*], S[*], A, Id]:
  def name: String
  def definition: IndexDefinition[A, Id]

  def named(name: String): OpenSearchIndex[F, S, A, Id]
  def withRefresh(refresh: Refresh): OpenSearchIndex[F, S, A, Id]
  def withRouting(routing: String): OpenSearchIndex[F, S, A, Id]
  def withTimeout(timeout: FiniteDuration): OpenSearchIndex[F, S, A, Id]
  def withPipeline(name: String): OpenSearchIndex[F, S, A, Id]
  def withConflictRetries(count: Int): OpenSearchIndex[F, S, A, Id]
  def requiringAlias: OpenSearchIndex[F, S, A, Id]

  def create: F[Unit]
  def createIfAbsent: F[Boolean]
  def mappingDifferences: F[List[MappingDifference]]
  def updateMapping: F[Unit]
  def updateSettings(settings: IndexSettings): F[Unit]
  def drop: F[Unit]
  def dropIfExists: F[Boolean]
  def exists: F[Boolean]
  def refresh: F[Unit]

  def get(id: Id): F[Option[A]]
  def getVersioned(id: Id): F[Option[Versioned[A]]]
  def getMany(ids: Iterable[Id]): F[Map[Id, A]]

  def save(document: A): F[Written]
  def saveVersion(document: A, version: Long): F[Written]
  def insert(document: A): F[Written]
  def replace(document: Versioned[A]): F[Written]
  def update(id: Id, change: Update[A]): F[Written]
  def update(id: Id, change: Update[A], expected: DocumentVersion): F[Written]
  def upsert(document: A, change: Update[A]): F[Written]
  def delete(id: Id): F[Boolean]
  def delete(id: Id, expected: DocumentVersion): F[Boolean]
  def deleteVersion(id: Id, version: Long): F[Boolean]

  def updateAll(query: Query[A], change: Update[A]): F[ByQueryResult]
  def deleteAll(query: Query[A]): F[ByQueryResult]

  def saveAll(documents: Iterable[A]): F[BulkResult]
  def saveStream(documents: S[A], chunkSize: Int = 500)(using Streamable[S, A]): F[Long]
  def bulk(commands: Iterable[BulkCommand[A, Id]]): F[BulkResult]
  def attemptBulk(commands: Iterable[BulkCommand[A, Id]]): F[BulkResult]

  def count: F[Long]
  def search: SearchQuery[F, S, A, A, NoAggs]
  def search(query: Query[A]): SearchQuery[F, S, A, A, NoAggs]
