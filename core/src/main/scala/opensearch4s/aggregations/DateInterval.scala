package opensearch4s.aggregations

import scala.concurrent.duration.FiniteDuration

enum DateInterval:
  case Minute, Hour, Day, Week, Month, Quarter, Year
  case Every(duration: FiniteDuration)

  private[opensearch4s] def rendered: (String, String) =
    this match
      case Every(duration) => ("fixed_interval", s"${duration.toMillis}ms")
      case calendar        => ("calendar_interval", calendar.toString.toLowerCase)
