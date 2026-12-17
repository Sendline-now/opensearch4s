package opensearch4s.http

import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadLocalRandom

import scala.concurrent.duration.FiniteDuration

final case class RetryPolicy(attempts: Int, firstDelay: FiniteDuration, longestDelay: FiniteDuration):
  require(attempts >= 1, "a request is sent at least once")

  private[opensearch4s] def delayAfter(attempt: Int): FiniteDuration =
    val ceiling = math.min(longestDelay.toMillis, firstDelay.toMillis << math.min(attempt - 1, 20))
    FiniteDuration(ceiling / 2 + ThreadLocalRandom.current.nextLong(ceiling / 2 + 1), TimeUnit.MILLISECONDS)

  private[opensearch4s] def delayAfter(attempt: Int, asked: Option[FiniteDuration]): Option[FiniteDuration] =
    val own = delayAfter(attempt)
    asked.fold(Some(own))(wait => Option.when(wait <= longestDelay)(own.max(wait)))

object RetryPolicy:
  val Default: RetryPolicy = RetryPolicy(attempts = 4, firstDelay = FiniteDuration(100, TimeUnit.MILLISECONDS), longestDelay = FiniteDuration(3, TimeUnit.SECONDS))
  val Never: RetryPolicy   = Default.copy(attempts = 1)
