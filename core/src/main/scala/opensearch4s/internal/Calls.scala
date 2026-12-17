package opensearch4s.internal

import scala.concurrent.duration.FiniteDuration

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

import opensearch4s.{Effect, OpenSearchError}
import opensearch4s.http.{HttpRequest, HttpResponse}
import opensearch4s.json.{JsonBytes, JsonCodec, JsonError}

private[opensearch4s] final class Calls[F[*]](dispatcher: Dispatcher[F])(using F: Effect[F]):

  def respond[A](request: => HttpRequest)(read: (HttpRequest, HttpResponse) => A): F[A] = reading(request)(dispatcher.send)(read)

  def respondToEnd[A](request: => HttpRequest)(answered: HttpResponse => Unit)(read: (HttpRequest, HttpResponse) => A): F[A] =
    reading(request)(dispatcher.sendToEnd(_)(answered))(read)

  def raw(request: HttpRequest): F[HttpResponse] = dispatcher.send(request)

  def forget(request: HttpRequest): Unit = dispatcher.forget(request)

  def requestTimeout: FiniteDuration = dispatcher.requestTimeout

  def read[A](request: => HttpRequest)(read: JsonReader => A): F[A] =
    respond(request)((made, response) => if response.isSuccess then Calls.decoded(made, response)(read) else throw Calls.rejection(response))

  def decode[A](request: => HttpRequest)(using codec: JsonCodec[A]): F[A] = read(request)(codec.decode)

  def acknowledged(request: => HttpRequest): F[Unit] =
    respond(request) { (made, response) =>
      if !response.isSuccess then throw Calls.rejection(response)
      if !Calls.decoded(made, response)(WriteReader.acknowledged) then throw OpenSearchError.NotAcknowledged(made.toString)
    }

  def recover[A](fa: F[A])(handler: PartialFunction[Throwable, F[A]]): F[A] = F.handleErrorWith(fa)(error => handler.applyOrElse(error, F.raiseError[A]))

  def close: F[Unit] = dispatcher.close

  private def reading[A](request: => HttpRequest)(send: HttpRequest => F[HttpResponse])(read: (HttpRequest, HttpResponse) => A): F[A] =
    F.suspend {
      val made = request
      F.flatMap(send(made))(response => F.delay(read(made, response)))
    }

private[opensearch4s] object Calls:
  def rejection(response: HttpResponse): OpenSearchError = OpenSearchError.rejected(ErrorReader.of(response))

  def decoded[A](request: HttpRequest, response: HttpResponse)(read: JsonReader => A): A =
    try JsonBytes.readWith(response.body)(read)
    catch case error: JsonError => throw OpenSearchError.DecodingFailed(request.toString, error)
