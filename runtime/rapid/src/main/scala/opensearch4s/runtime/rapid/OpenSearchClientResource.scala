package opensearch4s.runtime.rapid

import rapid.Task

import opensearch4s.http.HttpBackend
import opensearch4s.{ClientSettings, OpenSearchClient}

import RapidInstances.given

object OpenSearchClientResource:

  def apply[A](settings: ClientSettings)(use: OpenSearchClient[Task, RapidStream] => Task[A]): Task[A] =
    withClient(OpenSearchClient[Task, RapidStream](settings))(use)

  def fromBackend[A](settings: ClientSettings, backend: HttpBackend)(use: OpenSearchClient[Task, RapidStream] => Task[A]): Task[A] =
    withClient(Task(OpenSearchClient.fromBackend[Task, RapidStream](settings, backend)))(use)

  private def withClient[A](acquire: Task[OpenSearchClient[Task, RapidStream]])(use: OpenSearchClient[Task, RapidStream] => Task[A]): Task[A] =
    acquire.flatMap(client => Task.defer(use(client)).guarantee(client.close))
