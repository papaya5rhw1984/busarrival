package com.ryu.busarrival

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryu.busarrival.ui.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 소프트키보드가 떠 있을 때 첫 탭이 키보드 내림에 먹히는 문제 우회:
// Initial 패스에서 소비 여부 무시하고 직접 탭 감지(드래그=스크롤은 제외).
private fun Modifier.tapSelect(key: Any?, onTap: () -> Unit): Modifier = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if ((c.position - down.position).getDistance() > slop) break  // 드래그 → 선택 안 함
            if (!c.pressed) { onTap(); break }                            // 손 뗌 → 탭 확정
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 데이터 모델
// ─────────────────────────────────────────────────────────────────────────────

/** 정류소 검색 후보 (getStationByName) */
data class StationCandidate(
    val stId: String,
    val stNm: String,    // 정류소명
    val arsId: String,   // 정류소번호 5자리
    val x: String = "",  // tmX 경도(ODsay 길찾기용)
    val y: String = ""   // tmY 위도
)

/** 노선의 경유 정류소 (busRouteInfo/getStaionByRoute) */
data class RouteStop(
    val seq: Int,
    val stationNm: String,
    val arsId: String,
    val stId: String
)

/** 한 노선의 도착 정보 (getStationByUid) */
data class BusArrival(
    val rtNm: String,        // 노선명 (예: "146")
    val busRouteId: String,
    val adirection: String,  // 방면
    val arrmsg1: String,     // 첫차 도착메시지
    val arrmsg2: String,     // 다음차 도착메시지
    val busType1: String,    // 0=일반,1=저상
    val busType2: String
) {
    val isLowFloor1: Boolean get() = busType1 == "1"
    val isLowFloor2: Boolean get() = busType2 == "1"

    /** arrmsg1 에서 "분"을 추출해 정렬용 키로 사용. 추출 불가 시 큰 값. */
    val sortKey: Int
        get() {
            val m = arrmsg1
            if (m.isBlank()) return 9000
            if (m.contains("곧 도착")) return 0
            if (m.contains("출발대기")) return 8000
            if (m.contains("운행종료") || m.contains("막차")) return 9999
            val min = Regex("(\\d+)\\s*분").find(m)?.groupValues?.get(1)?.toIntOrNull()
            val sec = Regex("(\\d+)\\s*초").find(m)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return if (min != null) min * 60 + sec else 7000
        }
}

/** UI 상태 */
sealed interface BusState {
    data object Idle : BusState
    data object Loading : BusState

    /** 정류소 검색 결과(후보 선택 단계) */
    data class Candidates(val keyword: String, val list: List<StationCandidate>) : BusState

    /** 특정 정류소의 노선별 도착 */
    data class Success(
        val station: StationCandidate,
        val arrivals: List<BusArrival>,
        val fetchedAtMs: Long,
        val fromCache: Boolean
    ) : BusState

    data class Empty(val message: String) : BusState
    data class Error(val message: String, val cached: Success?) : BusState
}

// 인기 정류소 칩 (정류소명으로 검색)
val POPULAR_STOPS = listOf(
    "강남역", "서울역버스환승센터", "사당역", "신촌오거리",
    "잠실역", "구로디지털단지역", "홍대입구역", "서울대입구역"
)

// ─────────────────────────────────────────────────────────────────────────────
// 즐겨찾기 (정류소 + 노선) — SharedPreferences 영구 저장
// ─────────────────────────────────────────────────────────────────────────────

data class FavStop(val stId: String, val stNm: String, val arsId: String)
data class FavRoute(val busRouteId: String, val rtNm: String)

object FavStore {
    private const val PREF = "bus_favs"
    private const val K_STOPS = "stops"
    private const val K_ROUTES = "routes"
    private const val SEP = "\u0001"   // 필드 구분자

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun loadStops(c: Context): List<FavStop> =
        (prefs(c).getStringSet(K_STOPS, emptySet()) ?: emptySet()).mapNotNull {
            val p = it.split(SEP); if (p.size >= 3) FavStop(p[2], p[1], p[0]) else null
        }.sortedBy { it.stNm }

    fun loadRoutes(c: Context): List<FavRoute> =
        (prefs(c).getStringSet(K_ROUTES, emptySet()) ?: emptySet()).mapNotNull {
            val p = it.split(SEP); if (p.size >= 2) FavRoute(p[0], p[1]) else null
        }.sortedBy { it.rtNm }

    /** 정류소 즐겨찾기 토글(arsId 기준). 반환=토글 후 등록 여부 */
    fun toggleStop(c: Context, f: FavStop): Boolean {
        val p = prefs(c)
        val cur = HashSet(p.getStringSet(K_STOPS, emptySet()) ?: emptySet())
        val existing = cur.firstOrNull { it.substringBefore(SEP) == f.arsId }
        val added: Boolean
        if (existing != null) { cur.remove(existing); added = false }
        else { cur.add("${f.arsId}$SEP${f.stNm}$SEP${f.stId}"); added = true }
        p.edit().putStringSet(K_STOPS, cur).apply()
        return added
    }

    /** 노선 즐겨찾기 토글(busRouteId 기준). 반환=토글 후 등록 여부 */
    fun toggleRoute(c: Context, f: FavRoute): Boolean {
        val p = prefs(c)
        val cur = HashSet(p.getStringSet(K_ROUTES, emptySet()) ?: emptySet())
        val existing = cur.firstOrNull { it.substringBefore(SEP) == f.busRouteId }
        val added: Boolean
        if (existing != null) { cur.remove(existing); added = false }
        else { cur.add("${f.busRouteId}$SEP${f.rtNm}"); added = true }
        p.edit().putStringSet(K_ROUTES, cur).apply()
        return added
    }

    // ── 최근 검색(순서 보존, 최신순, 최대 5) ──
    private const val K_RECENTS = "recents"
    private const val RS = "\u0002"    // 레코드 구분자

    fun loadRecents(c: Context): List<FavStop> {
        val raw = prefs(c).getString(K_RECENTS, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(RS).mapNotNull {
            val p = it.split(SEP); if (p.size >= 3) FavStop(p[2], p[1], p[0]) else null
        }
    }

    /** 정류소 조회 시 최근목록 맨 앞에 추가(중복은 위로, 최대 5개) */
    fun addRecent(c: Context, f: FavStop) {
        if (f.arsId.isBlank()) return
        val cur = loadRecents(c).filter { it.arsId != f.arsId }.toMutableList()
        cur.add(0, f)
        val raw = cur.take(5).joinToString(RS) { "${it.arsId}$SEP${it.stNm}$SEP${it.stId}" }
        prefs(c).edit().putString(K_RECENTS, raw).apply()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// org.json 방어적 파싱 헬퍼: itemList 가 JSONObject(단일) / JSONArray(복수) / 없음
// ─────────────────────────────────────────────────────────────────────────────

/** msgBody.itemList 를 항상 List<JSONObject> 로 정규화 */
fun extractItemList(root: JSONObject): List<JSONObject> {
    val body = root.optJSONObject("msgBody") ?: return emptyList()
    val out = ArrayList<JSONObject>()
    when (val item = body.opt("itemList")) {
        is JSONArray -> for (i in 0 until item.length()) item.optJSONObject(i)?.let { out.add(it) }
        is JSONObject -> out.add(item)
        else -> { /* null / 비어있음 */ }
    }
    return out
}

/** msgHeader.headerCd 가 "0" 이 아니면 에러 메시지 반환, 정상이면 null */
fun headerError(root: JSONObject): String? {
    val header = root.optJSONObject("msgHeader") ?: return null
    val cd = header.optString("headerCd")
    if (cd.isNotEmpty() && cd != "0") {
        return header.optString("headerMsg").ifBlank { "조회 오류 ($cd)" }
    }
    return null
}

// ─────────────────────────────────────────────────────────────────────────────
// 데이터 소스: 서울 TOPIS 버스 도착정보 (무키 외부 라이브러리 X) + throttle + 캐시
// ─────────────────────────────────────────────────────────────────────────────

object BusRepository {
    private const val BASE = "http://ws.bus.go.kr/api/rest/stationinfo/"
    private const val THROTTLE_WINDOW_MS = 60_000L
    private const val MAX_CALLS_PER_WINDOW = 2

    // 정류소(arsId)별 최근 호출 타임스탬프 (정류소/검색 변경 시는 force=true 로 우회)
    private val callTimestamps = HashMap<String, ArrayDeque<Long>>()

    // arsId 별 마지막 성공 도착 캐시 (앱 세션 메모리)
    private val cache = HashMap<String, BusState.Success>()

    fun cachedFor(arsId: String): BusState.Success? = cache[arsId]

    private fun allow(key: String, nowMs: Long): Boolean {
        val q = callTimestamps.getOrPut(key) { ArrayDeque() }
        while (q.isNotEmpty() && nowMs - q.first() > THROTTLE_WINDOW_MS) q.removeFirst()
        return q.size < MAX_CALLS_PER_WINDOW
    }

    private fun record(key: String, nowMs: Long) {
        callTimestamps.getOrPut(key) { ArrayDeque() }.addLast(nowMs)
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
        }
        return try {
            val code = conn.responseCode
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
        } finally {
            conn.disconnect()
        }
    }

    /** ① 정류소명 검색 (getStationByName). 검색은 항상 즉시 허용. */
    suspend fun searchStations(keyword: String): BusState {
        val kw = keyword.trim()
        if (kw.isEmpty()) return BusState.Idle
        return withContext(Dispatchers.IO) {
            try {
                val enc = URLEncoder.encode(kw, "UTF-8")
                val url = BASE + "getStationByName?serviceKey=${BuildConfig.BUS_API_KEY}" +
                    "&stSrch=$enc&resultType=json"
                parseStations(kw, httpGet(url))
            } catch (e: Exception) {
                BusState.Error("네트워크 오류: ${e.message ?: "연결 실패"}", null)
            }
        }
    }

    /** ② 정류소 도착 조회 (getStationByUid). force=true 면 throttle 무시. */
    suspend fun fetchArrivals(station: StationCandidate, force: Boolean): BusState {
        val now = System.currentTimeMillis()
        val key = station.arsId
        if (key.isBlank()) return BusState.Idle

        if (!force && !allow(key, now)) {
            val c = cache[key]
            return c?.copy(fromCache = true)
                ?: BusState.Error("잠시 후 다시 시도해 주세요 (1분에 2회까지 조회).", null)
        }

        return withContext(Dispatchers.IO) {
            try {
                val url = BASE + "getStationByUid?serviceKey=${BuildConfig.BUS_API_KEY}" +
                    "&arsId=${URLEncoder.encode(key, "UTF-8")}&resultType=json"
                val body = httpGet(url)
                record(key, now)
                parseArrivals(station, body, now)
            } catch (e: Exception) {
                BusState.Error(
                    "네트워크 오류: ${e.message ?: "연결 실패"}",
                    cache[key]?.copy(fromCache = true)
                )
            }
        }
    }

    /** 자동완성 보강: 정류소(arsId)에 오는 노선들 + 방면 한 줄 (throttle/캐시 미적용, 실패 null). */
    suspend fun stopRoutes(arsId: String): String? = withContext(Dispatchers.IO) {
        try {
            val url = BASE + "getStationByUid?serviceKey=${BuildConfig.BUS_API_KEY}" +
                "&arsId=${URLEncoder.encode(arsId, "UTF-8")}&resultType=json"
            val body = httpGet(url)
            if (body.isBlank()) return@withContext null
            val root = JSONObject(body)
            if (headerError(root) != null) return@withContext null
            val items = extractItemList(root)
            if (items.isEmpty()) return@withContext null
            val routes = items.mapNotNull { it.optString("rtNm").ifBlank { null } }.distinct()
            val dir = items.firstNotNullOfOrNull { it.optString("adirection").ifBlank { null } }
            val routeStr = routes.take(6).joinToString("·") + if (routes.size > 6) " 외" else ""
            listOfNotNull(
                routeStr.ifBlank { null },
                dir?.let { "$it 방면" }
            ).joinToString(" · ").ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    /** 노선의 경유 정류소 순서. 엔드포인트명이 환경마다 달라 후보를 차례로 시도. (목록, 오류사유?) */
    suspend fun routeStops(busRouteId: String): Pair<List<RouteStop>, String?> = withContext(Dispatchers.IO) {
        var lastErr: String? = null
        for (op in listOf("getStaionsByRouteList", "getStaionByRoute")) {
            val (list, err) = fetchRouteStops(op, busRouteId)
            if (list.isNotEmpty()) return@withContext list to null
            if (err != null) lastErr = err
        }
        emptyList<RouteStop>() to (lastErr ?: "경유 정류장이 없습니다.")
    }

    private fun fetchRouteStops(op: String, busRouteId: String): Pair<List<RouteStop>, String?> {
        return try {
            val url = "http://ws.bus.go.kr/api/rest/busRouteInfo/$op" +
                "?serviceKey=${BuildConfig.BUS_API_KEY}" +
                "&busRouteId=${URLEncoder.encode(busRouteId, "UTF-8")}&resultType=json"
            val body = httpGet(url)
            if (body.isBlank()) return emptyList<RouteStop>() to "빈 응답입니다."
            val root = try {
                JSONObject(body)
            } catch (e: Exception) {
                // data.go.kr 인증 오류 등은 JSON이 아니라 XML로 옴 → 사유 추정
                val up = body.uppercase()
                val msg = when {
                    up.contains("NOT_REGISTERED") || up.contains("REGISTERED_ERROR") || body.contains("등록되지") ->
                        "이 키가 '노선정보 조회' 서비스에 활용신청이 안 돼 있어요. data.go.kr에서 추가 신청 필요."
                    up.contains("LIMITED") || up.contains("EXCEED") || body.contains("초과") ->
                        "API 일일 호출 한도를 초과했어요."
                    else -> "응답 파싱 실패: " + body.take(100)
                }
                return emptyList<RouteStop>() to msg
            }
            headerError(root)?.let { return emptyList<RouteStop>() to it }
            val list = extractItemList(root).mapNotNull { o ->
                val nm = o.optString("stationNm")
                if (nm.isBlank()) return@mapNotNull null
                RouteStop(
                    seq = o.optString("seq").toIntOrNull() ?: 0,
                    stationNm = nm,
                    arsId = o.optString("arsId"),
                    stId = o.optString("station")
                )
            }.sortedBy { it.seq }
            if (list.isEmpty()) emptyList<RouteStop>() to "경유 정류장이 없습니다."
            else list to null
        } catch (e: Exception) {
            emptyList<RouteStop>() to ("네트워크 오류: ${e.message ?: "연결 실패"}")
        }
    }

    /** 정류소 검색 응답 파싱 (python 검증과 동일 로직) */
    fun parseStations(keyword: String, body: String): BusState {
        if (body.isBlank()) return BusState.Error("빈 응답입니다.", null)
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            return BusState.Error("응답 형식 오류입니다.", null)
        }
        headerError(root)?.let { return BusState.Empty(it) }

        val items = extractItemList(root)
        if (items.isEmpty()) {
            return BusState.Empty("'$keyword' 검색 결과가 없습니다. 정류소명을 확인해 주세요.")
        }
        val cands = items.mapNotNull { o ->
            val nm = o.optString("stNm")
            val ars = o.optString("arsId")
            if (nm.isBlank() && ars.isBlank()) null
            else StationCandidate(
                stId = o.optString("stId"),
                stNm = nm,
                arsId = ars,
                x = o.optString("tmX"),
                y = o.optString("tmY")
            )
        }
        if (cands.isEmpty()) return BusState.Empty("검색 결과가 없습니다.")
        return BusState.Candidates(keyword, cands)
    }

    /** 도착 응답 파싱 (python 검증과 동일 로직) */
    fun parseArrivals(station: StationCandidate, body: String, nowMs: Long): BusState {
        if (body.isBlank()) {
            return BusState.Error("빈 응답입니다.", cache[station.arsId]?.copy(fromCache = true))
        }
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            return BusState.Error("응답 형식 오류입니다.", cache[station.arsId]?.copy(fromCache = true))
        }
        headerError(root)?.let { return BusState.Empty(it) }

        val items = extractItemList(root)
        if (items.isEmpty()) {
            return BusState.Empty("도착 예정 버스가 없습니다. 막차 이후이거나 정류소를 확인해 주세요.")
        }
        val arrivals = items.mapNotNull { o ->
            val rt = o.optString("rtNm")
            if (rt.isBlank()) return@mapNotNull null
            BusArrival(
                rtNm = rt,
                busRouteId = o.optString("busRouteId"),
                adirection = o.optString("adirection"),
                arrmsg1 = o.optString("arrmsg1"),
                arrmsg2 = o.optString("arrmsg2"),
                busType1 = o.optString("busType1"),
                busType2 = o.optString("busType2")
            )
        }.sortedBy { it.sortKey }

        if (arrivals.isEmpty()) {
            return BusState.Empty("도착 예정 버스가 없습니다.")
        }

        // 정류소명이 응답에 있으면 보강
        val respStNm = items.firstOrNull()?.optString("stNm").orEmpty()
        val stationFinal = if (respStNm.isNotBlank() && station.stNm.isBlank())
            station.copy(stNm = respStNm) else station

        val success = BusState.Success(stationFinal, arrivals, nowMs, fromCache = false)
        cache[station.arsId] = success
        return success
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Activity
// ─────────────────────────────────────────────────────────────────────────────

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    BusScreen()
                }
            }
        }
    }
}

private fun timeText(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(ms))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BusScreen() {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<StationCandidate?>(null) }  // 현재 조회 중인 정류소
    var lastPicked by remember { mutableStateOf<String?>(null) }          // 방금 고른 정류소명(재검색 방지)
    var state by remember { mutableStateOf<BusState>(BusState.Idle) }
    var loading by remember { mutableStateOf(false) }
    var routeInfo by remember { mutableStateOf<Map<String, String>>(emptyMap()) }  // arsId → "노선·방면"
    var routeView by remember { mutableStateOf<Triple<String, String, List<RouteStop>>?>(null) } // (id, 노선명, 정류장들)
    var routeLoading by remember { mutableStateOf(false) }   // 노선 경유정류장 받는 중
    var journeyOpen by remember { mutableStateOf(false) }    // 길찾기 화면 오버레이

    // 즐겨찾기(영구 저장) — 토글 시 다시 로드해 화면 갱신
    var favStops by remember { mutableStateOf(FavStore.loadStops(context)) }
    var favRoutes by remember { mutableStateOf(FavStore.loadRoutes(context)) }
    var recents by remember { mutableStateOf(FavStore.loadRecents(context)) }   // 최근 검색(최신순)
    fun toggleStopFav(f: FavStop) { FavStore.toggleStop(context, f); favStops = FavStore.loadStops(context) }
    fun toggleRouteFav(f: FavRoute) { FavStore.toggleRoute(context, f); favRoutes = FavStore.loadRoutes(context) }

    // 노선 경유 정류장 화면 열기(즐겨찾기 노선 칩·버스 카드 공통)
    // ⛔ 비활성화: '서울특별시_노선정보조회 서비스(busRouteInfo)' 활용신청 전까지 막아둠.
    //    → data.go.kr 활용신청 승인되면 아래 /* */ 블록 주석을 풀고, 그 위 no-op 줄을 지우면 복구됨.
    fun openRouteById(busRouteId: String, rtNm: String) {
        return  // 노선 보기 기능 임시 비활성화 (활용신청 후 이 줄 삭제)
        /* ── 노선정보조회 활용신청 후 복구 ──
        if (routeLoading || loading) return
        routeLoading = true
        scope.launch {
            val (rs, _) = BusRepository.routeStops(busRouteId)
            routeLoading = false
            if (rs.isNotEmpty()) {
                routeView = Triple(busRouteId, rtNm, rs)
            } else {
                Toast.makeText(
                    context,
                    "이 노선의 경유 정류장 정보를 아직 불러올 수 없어요.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        */
    }
    fun openRoute(a: BusArrival) = openRouteById(a.busRouteId, a.rtNm)

    // 정류소 도착 조회. force=true → throttle 무시(선택/칩). 새로고침은 force=false.
    fun loadArrivals(station: StationCandidate, force: Boolean) {
        if (loading) return            // 로딩 중복 차단
        loading = true
        state = BusState.Loading
        scope.launch {
            val result = BusRepository.fetchArrivals(station, force)
            selected = station
            state = result
            loading = false
            // 최근 검색 기록(중복은 위로)
            if (station.arsId.isNotBlank()) {
                FavStore.addRecent(context, FavStop(station.stId, station.stNm, station.arsId))
                recents = FavStore.loadRecents(context)
            }
        }
    }

    // 즐겨찾기 정류소 칩 탭 → 도착 조회
    fun openFavStop(f: FavStop) {
        lastPicked = f.stNm
        query = f.stNm
        focus.clearFocus()
        loadArrivals(StationCandidate(f.stId, f.stNm, f.arsId), force = true)
    }

    // 입력 디바운스 자동완성: 2글자 이상이면 잠깐 멈춘 뒤 실시간 정류소 검색
    LaunchedEffect(query) {
        val k = query.trim()
        if (k == lastPicked) return@LaunchedEffect           // 방금 고른 정류소면 재검색 안 함
        when {
            k.isEmpty() -> if (selected == null) state = BusState.Idle
            k.length < 2 -> Unit
            else -> {
                delay(350)
                if (k != query.trim()) return@LaunchedEffect   // 입력이 멈췄을 때만
                routeInfo = emptyMap()
                val result = BusRepository.searchStations(k)
                if (k != query.trim()) return@LaunchedEffect
                state = result
                // 후보별 노선·방면 보강(병렬 아님, 순차로 채워짐)
                if (result is BusState.Candidates) {
                    val acc = HashMap<String, String>()
                    for (c in result.list.take(8)) {
                        if (k != query.trim()) break
                        BusRepository.stopRoutes(c.arsId)?.let {
                            acc[c.arsId] = it
                            routeInfo = HashMap(acc)
                        }
                    }
                }
            }
        }
    }

    // 길찾기 기능 제거됨 (정류소 위치 식별이 어려워 비활성화)
    // if (journeyOpen) {
    //     JourneyScreen(onBack = { journeyOpen = false })
    //     return
    // }

    // 노선도 보기 모드: 버스 카드 클릭 시 그 노선의 경유 정류장 화면으로 전환
    val rv = routeView
    if (rv != null) {
        BusRouteScreen(
            rv.first, rv.second, rv.third,
            isFav = favRoutes.any { it.busRouteId == rv.first },
            onToggleFav = { toggleRouteFav(FavRoute(rv.first, rv.second)) },
            onBack = { routeView = null }
        )
        return
    }

    // 뒤로가기: 결과/검색 화면이면 홈으로 복귀(앱 종료 X). 홈(빈 화면)에서만 기본 종료.
    BackHandler(enabled = state != BusState.Idle || query.isNotEmpty()) {
        query = ""
        selected = null
        lastPicked = null
        state = BusState.Idle
        focus.clearFocus()
    }

    Column(Modifier.fillMaxSize()) {
        // 헤더
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primary)
                .padding(16.dp, 14.dp, 12.dp, 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("버스 도착", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "서울 실시간 버스 도착정보 · 정류소명으로 조회",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            // 길찾기 버튼 제거됨
        }

        // 검색창 (입력하면 자동완성으로 후보가 떠요)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp, 10.dp, 12.dp, 4.dp),
            placeholder = { Text("정류소명 입력 (예: 강남역)") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
        )

        // 최근 검색 (최대 3) — 빠른 재조회
        if (recents.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp, 2.dp, 12.dp, 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "최근",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
                recents.take(3).forEach { f ->
                    Box(
                        Modifier
                            .padding(end = 8.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
                            .clickable { openFavStop(f) }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            "🕘 ${f.stNm}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp, maxLines = 1
                        )
                    }
                }
            }
        }

        // 상태바: 갱신시각 + 새로고침 (도착 화면일 때만)
        val s = state
        if (s is BusState.Success) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 0.dp, 8.dp, 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${s.station.stNm} (${s.station.arsId}) · ${timeText(s.fetchedAtMs)} 갱신" +
                        if (s.fromCache) " (캐시)" else "",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                val stopFav = favStops.any { it.arsId == s.station.arsId }
                IconButton(onClick = {
                    toggleStopFav(FavStop(s.station.stId, s.station.stNm, s.station.arsId))
                }) {
                    Icon(
                        if (stopFav) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = "즐겨찾기",
                        tint = if (stopFav) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = {
                    selected?.let { loadArrivals(it, force = false) }
                }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "새로고침")
                }
            }
        }

        // 실패 시 캐시 배너
        val errCached = (s as? BusState.Error)?.cached
        if (s is BusState.Error) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp, 4.dp, 12.dp, 4.dp)
                    .background(Color(0xFFFFE3E3), RoundedCornerShape(10.dp))
                    .padding(12.dp, 8.dp)
            ) {
                Text(
                    (if (errCached != null) "오프라인/조회 실패 — 마지막 데이터 표시\n" else "") + s.message,
                    color = Color(0xFFB00020),
                    fontSize = 12.sp
                )
            }
        }

        Box(Modifier.fillMaxSize()) {
            when (s) {
                is BusState.Idle ->
                    FavoritesHome(
                        favStops, favRoutes,
                        onOpenStop = { f -> openFavStop(f) },
                        onOpenRoute = { f -> openRouteById(f.busRouteId, f.rtNm) },
                        onRemoveStop = { f -> toggleStopFav(f) },
                        onRemoveRoute = { f -> toggleRouteFav(f) }
                    )

                is BusState.Loading ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }

                is BusState.Candidates ->
                    CandidateList(s.list, routeInfo) { st ->
                        lastPicked = st.stNm
                        query = st.stNm        // 입력창에 선택한 정류소명 채움
                        focus.clearFocus()     // 키패드 내림
                        loadArrivals(st, force = true)
                    }

                is BusState.Empty ->
                    CenterHint(s.message)

                is BusState.Success ->
                    ArrivalList(
                        s.arrivals,
                        isFav = { a -> favRoutes.any { it.busRouteId == a.busRouteId } },
                        onToggleFav = { a -> toggleRouteFav(FavRoute(a.busRouteId, a.rtNm)) },
                        onRouteClick = { a -> openRoute(a) }
                    )

                is BusState.Error ->
                    if (errCached != null)
                        ArrivalList(
                            errCached.arrivals,
                            isFav = { a -> favRoutes.any { it.busRouteId == a.busRouteId } },
                            onToggleFav = { a -> toggleRouteFav(FavRoute(a.busRouteId, a.rtNm)) },
                            onRouteClick = { a -> openRoute(a) }
                        )
                    else CenterHint(s.message)
            }

            if (routeLoading) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0x66000000)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun CenterHint(text: String) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

// 홈(검색 전): 즐겨찾기 목록(정류소 + 노선). 비어 있으면 안내.
@Composable
private fun FavoritesHome(
    stops: List<FavStop>,
    routes: List<FavRoute>,
    onOpenStop: (FavStop) -> Unit,
    onOpenRoute: (FavRoute) -> Unit,
    onRemoveStop: (FavStop) -> Unit,
    onRemoveRoute: (FavRoute) -> Unit
) {
    if (stops.isEmpty() && routes.isEmpty()) {
        CenterHint("정류소를 검색해 도착정보를 보고,\n별(⭐)을 누르면 여기 즐겨찾기에 모여요.")
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (stops.isNotEmpty()) {
            item { FavSectionHeader("⭐ 즐겨찾는 정류소") }
            items(stops) { f ->
                FavRow("📍", f.stNm, "정류소번호 ${f.arsId}", { onOpenStop(f) }, { onRemoveStop(f) })
            }
        }
        /* ⛔ 노선 즐겨찾기 비활성화 — 버스번호만 덩그러니 있으면 의미가 없어서 숨김.
           (노선 경유정류장 보기 살아나면 아래 주석 풀어 복구)
        if (routes.isNotEmpty()) {
            item { FavSectionHeader("⭐ 즐겨찾는 노선") }
            items(routes) { f ->
                FavRow("🚌", "${f.rtNm}번", "경유 정류장 보기", { onOpenRoute(f) }, { onRemoveRoute(f) })
            }
        }
        */
    }
}

@Composable
private fun FavSectionHeader(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(4.dp, 6.dp, 4.dp, 2.dp)
    )
}

@Composable
private fun FavRow(
    icon: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            Modifier.padding(14.dp, 8.dp, 4.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(icon, fontSize = 18.sp, modifier = Modifier.padding(end = 10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Star, contentDescription = "즐겨찾기 해제", tint = Color(0xFFFFC107))
            }
        }
    }
}

@Composable
private fun CandidateList(
    list: List<StationCandidate>,
    info: Map<String, String>,
    onPick: (StationCandidate) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                "정류소 ${list.size}곳 — 선택하세요",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(4.dp, 4.dp)
            )
        }
        items(list) { c ->
            Card(
                Modifier
                    .fillMaxWidth()
                    .tapSelect(c.arsId) { onPick(c) },
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            c.stNm.ifBlank { "(이름 없음)" },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "정류소번호 ${c.arsId}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                        info[c.arsId]?.let { line ->
                            Text(
                                line,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 3.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text(
                        "도착보기 ›",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun ArrivalList(
    arrivals: List<BusArrival>,
    isFav: (BusArrival) -> Boolean,
    onToggleFav: (BusArrival) -> Unit,
    onRouteClick: (BusArrival) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(arrivals) { a -> ArrivalCard(a, isFav(a), { onToggleFav(a) }, onRouteClick) }
    }
}

@Composable
private fun ArrivalCard(
    a: BusArrival,
    fav: Boolean,
    onToggleFav: () -> Unit,
    onClick: (BusArrival) -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    Card(
        Modifier.fillMaxWidth().clickable { onClick(a) },
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            // 헤더: 노선명 원형 + 방면 + 즐겨찾기 별
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(40.dp)
                        .background(primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        a.rtNm,
                        color = Color.White,
                        fontSize = if (a.rtNm.length >= 4) 11.sp else 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${a.rtNm}번",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (a.adirection.isNotBlank()) {
                        Text(
                            "${a.adirection} 방면",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                // ⛔ 노선 즐겨찾기 별표 비활성화 (의미 없는 버스번호 단독 즐겨찾기 방지)
                /*
                IconButton(onClick = onToggleFav) {
                    Icon(
                        if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = "노선 즐겨찾기",
                        tint = if (fav) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                */
            }
            Spacer(Modifier.height(8.dp))

            // 첫차 (강조)
            ArrivalLine("첫차", a.arrmsg1, a.isLowFloor1, primary, emphasize = true)
            // 다음차 (보조)
            if (a.arrmsg2.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                ArrivalLine("다음", a.arrmsg2, a.isLowFloor2, primary, emphasize = false)
            }
        }
    }
}

@Composable
private fun ArrivalLine(
    label: String,
    msg: String,
    lowFloor: Boolean,
    accent: Color,
    emphasize: Boolean
) {
    val isArriving = msg.contains("곧 도착")
    val isClosed = msg.contains("운행종료") || msg.contains("막차")
    val msgColor = when {
        isClosed -> Color(0xFF8A98A8)
        isArriving -> Color(0xFFE6186C)
        emphasize -> accent
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(6.dp)
                )
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text(
                label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            msg.ifBlank { "정보 없음" },
            fontSize = if (emphasize) 15.sp else 13.sp,
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.Medium,
            color = msgColor,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (lowFloor) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .background(Color(0xFF1B8A4B), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text("저상", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 노선도: 버스 노선의 경유 정류장 순서 → 정류장 탭 시 실시간 도착
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun BusRouteScreen(
    busRouteId: String,
    rtNm: String,
    stops: List<RouteStop>,
    isFav: Boolean,
    onToggleFav: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<BusState>(BusState.Idle) }
    var detailLoading by remember { mutableStateOf(false) }

    BackHandler { onBack() }

    fun tapStop(s: RouteStop) {
        if (detailLoading) return
        if (expanded == s.arsId) { expanded = null; return }
        expanded = s.arsId
        detail = BusState.Loading
        detailLoading = true
        scope.launch {
            detail = BusRepository.fetchArrivals(
                StationCandidate(s.stId, s.stationNm, s.arsId), force = true
            )
            detailLoading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primary)
                .padding(8.dp, 12.dp, 16.dp, 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onBack() }.padding(horizontal = 10.dp)
            )
            Column(Modifier.weight(1f)) {
                Text("${rtNm}번 노선", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    "정류장을 누르면 실시간 도착이 떠요",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onToggleFav) {
                Icon(
                    if (isFav) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = "노선 즐겨찾기",
                    tint = if (isFav) Color(0xFFFFC107) else Color.White
                )
            }
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(0.dp, 0.dp, 0.dp, 24.dp)
        ) {
            items(stops) { s ->
                StopRow(
                    stop = s,
                    expanded = expanded == s.arsId,
                    detail = if (expanded == s.arsId) detail else null
                ) { tapStop(s) }
            }
        }
    }
}

@Composable
private fun StopRow(
    stop: RouteStop,
    expanded: Boolean,
    detail: BusState?,
    onClick: () -> Unit
) {
    val color = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(46.dp)) {
            Box(Modifier.width(28.dp).height(46.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(4.dp).fillMaxSize().background(color))
                Box(Modifier.size(if (expanded) 18.dp else 13.dp).background(Color.White, CircleShape))
                Box(Modifier.size(if (expanded) 12.dp else 9.dp).background(color, CircleShape))
            }
            Spacer(Modifier.width(12.dp))
            Text(
                stop.stationNm,
                fontSize = 15.sp,
                fontWeight = if (expanded) FontWeight.Bold else FontWeight.Medium,
                color = if (expanded) color else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (stop.arsId.isNotBlank()) {
                Text(stop.arsId, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (expanded) "▲" else "▼", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded && detail != null) {
            Box(Modifier.padding(start = 40.dp, bottom = 10.dp, top = 2.dp)) {
                StopDetail(detail, color)
            }
        }
    }
}

@Composable
private fun StopDetail(state: BusState, accent: Color) {
    when (state) {
        BusState.Loading ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("불러오는 중…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        is BusState.Success ->
            Column {
                if (state.arrivals.isEmpty()) {
                    Text("도착 예정 버스 없음", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    state.arrivals.take(8).forEach { a ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(18.dp).background(accent, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(a.rtNm, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${a.rtNm}번",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                a.arrmsg1.ifBlank { "-" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (a.arrmsg1.contains("곧 도착")) Color(0xFFE6186C) else accent,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        is BusState.Empty -> Text(state.message, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        is BusState.Error -> Text(state.message, fontSize = 12.sp, color = Color(0xFFB00020))
        else -> {}
    }
}