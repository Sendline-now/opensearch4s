package opensearch4s

import opensearch4s.internal.Encoded
import opensearch4s.fields.{DateField, Distance, GeoPointField, NumberField, NumericField}

enum ScoreMode(private[opensearch4s] val rendered: String):
  case Avg      extends ScoreMode("avg")
  case Max      extends ScoreMode("max")
  case Min      extends ScoreMode("min")
  case Sum      extends ScoreMode("sum")
  case Multiply extends ScoreMode("multiply")

enum NestedScore(private[opensearch4s] val rendered: String):
  case Avg  extends NestedScore("avg")
  case Max  extends NestedScore("max")
  case Min  extends NestedScore("min")
  case Sum  extends NestedScore("sum")
  case Zero extends NestedScore("none")

enum BoostMode(private[opensearch4s] val rendered: String):
  case Multiply extends BoostMode("multiply")
  case Replace  extends BoostMode("replace")
  case Sum      extends BoostMode("sum")
  case Avg      extends BoostMode("avg")
  case Max      extends BoostMode("max")
  case Min      extends BoostMode("min")

enum DecayCurve(private[opensearch4s] val rendered: String):
  case Gauss       extends DecayCurve("gauss")
  case Linear      extends DecayCurve("linear")
  case Exponential extends DecayCurve("exp")

enum FieldModifier(private[opensearch4s] val rendered: String):
  case Identity   extends FieldModifier("none")
  case Log1p      extends FieldModifier("log1p")
  case Ln1p       extends FieldModifier("ln1p")
  case Square     extends FieldModifier("square")
  case SquareRoot extends FieldModifier("sqrt")
  case Reciprocal extends FieldModifier("reciprocal")

enum ScoreFunction[E]:
  private[opensearch4s] case Weighted(filter: Query[E], weight: Double)
  private[opensearch4s] case FieldValue(path: String, factor: Double, modifier: FieldModifier, missing: Double)
  private[opensearch4s] case Decay(curve: DecayCurve, path: String, origin: Encoded, scale: Encoded, decay: Double)
  private[opensearch4s] case Scripted(script: Script)

object ScoreFunction:
  def weight[E](filter: Query[E], weight: Double): ScoreFunction[E] = Weighted(filter, weight)

  def fieldValue[E](field: NumericField[E, ?], factor: Double = 1.0, modifier: FieldModifier = FieldModifier.Identity, missing: Double = 1.0): ScoreFunction[E] =
    FieldValue(field.path, factor, modifier, missing)

  def near[E, V](field: NumberField[E, V], origin: V, scale: Double, curve: DecayCurve = DecayCurve.Gauss, decay: Double = 0.5): ScoreFunction[E] =
    Decay(curve, field.path, Encoded(origin)(using field.codec), Encoded(scale), decay)

  def recent[E](field: DateField[E, ?], scale: String, curve: DecayCurve = DecayCurve.Gauss, decay: Double = 0.5): ScoreFunction[E] =
    Decay(curve, field.path, Encoded("now"), Encoded(scale), decay)

  def close[E](field: GeoPointField[E], origin: GeoPoint, scale: Distance, curve: DecayCurve = DecayCurve.Gauss, decay: Double = 0.5): ScoreFunction[E] =
    Decay(curve, field.path, Encoded(origin), Encoded(scale.rendered), decay)

  def script[E](script: Script): ScoreFunction[E] = Scripted(script)
