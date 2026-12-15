package space.kscience.krootio.geometry

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import space.kscience.kmath.geometry.euclidean3d.Float32Vector3D

@Serializable
public data class FairTrackParam(
    val fX: Double,
    val fY: Double,
    val fZ: Double,
    val fTx: Double,
    val fTy: Double,
    val fQp: Double,
)

public fun FairTrackParam.toVector(): Float32Vector3D = Float32Vector3D(fX,fY,fZ)

@Serializable
public data class CbmStsTrack(
    val fParamFirst: FairTrackParam,
    val fParamLast: FairTrackParam,
)

@Serializable
public data class BmnGlobalTrack(
    val fParamFirst: FairTrackParam,
    val fParamLast: FairTrackParam,
)

public class BmnEventContainer(
    public val cbmTracks: List<CbmStsTrack>,
    public val bmnGlobalTracks: List<BmnGlobalTrack>,
)
