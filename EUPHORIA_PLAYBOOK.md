# EUPHORIA DJ â€” MASTER BUILD PLAYBOOK (PixelPlayer Fork)

## AGENT OPERATING PROTOCOL (MANDATORY â€” READ FIRST)
You are executing a token-budgeted, phase-by-phase build on `PixelPlayer`.
1. **ONE MICRO-TASK ONLY:** Execute ONLY the single task ID the user specifies (e.g., `M1.1`). Never start the next task.
2. **NO REPO SCANNING:** Read ONLY the files listed under `READ ONLY` for the active task (plus this file's top header). Never search or list unrelated directories.
3. **NEVER RUN GRADLE / TERMINAL BUILDS:** Do NOT run `gradlew`, `compileDebugKotlin`, or unit tests. The user runs all builds and tests externally to save agent tokens.
4. **ISOLATION FIRST:** Put all new code under `com.lostf1sh.pixelplayeross.dj.*` and persist all new data in a separate `DjDatabase`. NEVER modify `PixelPlayerDatabase.kt` or existing Room migrations.
5. **HARD STOP GATE:** When finished editing the listed files:
   - Check off the completed task in the `PROGRESS CHECKLIST` below.
   - Output a 5-line summary (files touched + key classes created) and the exact `VERIFY` command.
   - **STOP and wait** for the user to confirm verification before doing anything else.

---

## REPO GROUND TRUTH
- **Root package:** `com.lostf1sh.pixelplayeross`
- **Feature root:** `com.lostf1sh.pixelplayeross.dj`
- **SDK / JVM:** `compileSdk = 37`, `minSdk = 30`, `targetSdk = 37`, `JVM 21`
- **Stack:** Kotlin `2.4.10`, KSP `2.3.10`, Room `2.8.4` (`room.generateKotlin = true`), Hilt `2.60.1`, Media3 `1.10.1` (+ Jellyfin FFmpeg decoder), WorkManager `2.11.2`, OkHttp `5.4.0`, `kotlinx-serialization-json` `1.11.0`, Compose BOM `2026.09.00` (Material 3 Expressive).
- **Testing:** JUnit 5 (`org.junit.jupiter.api.*` via `useJUnitPlatform()`), MockK `1.14.11`, Turbine `1.2.1`, Coroutines Test `1.11.0`.
- **Existing Upstream Touchpoints (touch ONLY when explicitly named in `CREATE / EDIT`):**
  - `data/database/SongEntity.kt`, `data/database/PlaylistEntity.kt`, `data/repository/MusicRepository.kt`, `data/stats/PlaybackStatsRepository.kt`
  - `data/service/MusicService.kt`, `data/service/player/TransitionController.kt`, `data/service/player/SmartCrossfadePlanner.kt`
  - `presentation/navigation/AppNavigation.kt`, `presentation/screens/PlaylistDetailScreen.kt`, `presentation/viewmodel/PlaylistViewModel.kt`, `presentation/viewmodel/PlaybackStateHolder.kt`

---

## PROGRESS CHECKLIST
### Milestone 1 â€” Offline Audio Intelligence & Smart Reorder
- [x] **M1.1** Domain models & `CamelotWheel` harmonic/BPM math + JUnit 5 tests
- [x] **M1.2** `SmartReorderEngine` (Smooth / Build / Wind-Down / Wave Arc) + Guardrails + JUnit 5 tests
- [x] **M1.3** Isolated `DjDatabase` (Room entities/DAOs) + Hilt `DjModule`
- [x] **M1.4** Pure-Kotlin PCM DSP analyzers (BPM, Camelot Key, Energy/LUFS, Intro/Outro/Drop, 200-bin peaks) + JUnit 5 tests
- [x] **M1.5** Android `MediaCodec` PCM decoder + `TrackAnalysisWorker` (`WorkManager`) + `DjAnalysisRepository`
- [x] **M1.6** Playlist Smart Reorder Flow Mode UI & BPM/Key badge wiring

### Milestone 2 â€” Euphoria DJ & 70/20/10 Discovery (`deepseek-flash`)
- [ ] **M2.1** Anti-fatigue Cooldown Shield, Nostalgia Injector & Prompt-Cacheable Library Manifest Builder + JUnit 5 tests
- [ ] **M2.2** `DeepSeekDjClient` (`deepseek-flash`, strict JSON schema, toggleable thinking, DataStore API key) + tests
- [ ] **M2.3** Zero-Hallucination Track Verifier & 30s Preview Resolver (iTunes/Deezer public API) + tests
- [ ] **M2.4** `EuphoriaDjRepository` (Wave-Arc local sets + 70/20/10 Discovery Crates + Keep/Pass feedback) + tests
- [ ] **M2.5** `EuphoriaDjViewModel` + Material 3 Expressive **Euphoria DJ Hub** screen + Nav wiring

### Milestone 3 â€” Dual-Deck Beat-Matched Auto-Mix & Visual Mix Editor
- [ ] **M3.1** Pure-Kotlin Biquad Filter DSP math & `BassSwapCurve` presets (Auto/Blend/Rise/Fade/Slam) + JUnit 5 tests
- [ ] **M3.2** Media3 `BassSwapAudioProcessor` (zero-allocation real-time PCM filter) + JUnit 5 tests
- [ ] **M3.3** `DualDeckMixEngine` (2-deck ExoPlayer handoff, LUFS leveling, tempo nudge, cue trim, album bypass)
- [ ] **M3.4** `MusicService` feature-flagged hook + Now Playing live `NEXT MIX` countdown & AI DJ cue card
- [ ] **M3.5** Stacked Dual-Waveform **Mix Editor** Compose screen + `MixEditorViewModel` + `DjDatabase` save

### Milestone 4 â€” Power-User Euphoria Polish
- [ ] **M4.1** Per-Device Auto-Profile (earbuds vs speaker) + Optional Soft-Ducking Offline TTS DJ Drops
- [ ] **M4.2** Highlight / "Best Part" Party Drop Mode + Continuous Offline Mix Renderer (WAV/M4A export)

---

# MILESTONE 1 â€” OFFLINE AUDIO INTELLIGENCE & SMART REORDER

## M1.1 â€” Domain Models & Camelot Wheel Math
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.1 only)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/CamelotWheel.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/domain/CamelotWheelTest.kt`

**SPEC:**
1. `DjModels.kt` (package `com.lostf1sh.pixelplayeross.dj.domain`, pure Kotlin, zero Android imports):
   - `enum class CamelotMode { A, B }`
   - `data class CamelotKey(val number: Int, val mode: CamelotMode)` with `init { require(number in 1..12) }`, `val label: String get() = "$number${mode.name}"`, and `companion object { fun parse(raw: String?): CamelotKey? }` (trims, case-insensitive, returns `null` for invalid/blank/out-of-range).
   - `enum class FlowMode { SMOOTH, BUILD, WIND_DOWN, WAVE_ARC }`
   - `enum class TransitionPreset { AUTO, BLEND, RISE, FADE, SLAM }`
   - `data class TrackAudioProfile(val songId: String, val bpm: Float, val camelotKey: CamelotKey?, val energy: Float, val lufs: Float, val durationMs: Long, val introEndMs: Long, val outroStartMs: Long, val peakDropMs: Long, val waveformPeaks: List<Float> = emptyList())`
   - `data class SmartReorderConfig(val flowMode: FlowMode = FlowMode.SMOOTH, val maxBpmDelta: Float = 12f, val allowHalfDoubleTime: Boolean = true, val bpmWeight: Float = 0.55f, val keyWeight: Float = 0.35f, val energyWeight: Float = 0.10f)`
2. `CamelotWheel.kt` (`object CamelotWheel`):
   - `fun harmonicDistance(from: CamelotKey?, to: CamelotKey?): Int` â€” null -> `3`; same -> `0`; circular `ringSteps = minOf(abs(a-b), 12 - abs(a-b))`; same mode -> `ringSteps.coerceAtMost(6)`; different mode & `ringSteps == 0` -> `1`; different mode & `ringSteps > 0` -> `(ringSteps + 1).coerceAtMost(6)`.
   - `fun normalizedKeyCost(from: CamelotKey?, to: CamelotKey?): Float` â€” `(harmonicDistance / 6f).coerceIn(0f, 1f)`.
   - `fun isHarmonicallyCompatible(from: CamelotKey?, to: CamelotKey?): Boolean` â€” non-null & distance `<= 1`.
   - `fun effectiveBpmDelta(fromBpm: Float, toBpm: Float, allowHalfDoubleTime: Boolean = true): Float` â€” invalid/<=0/NaN/Infinite -> `Float.MAX_VALUE`; else min of `|a-b|`, and if half/double enabled also `|a-2b|` and `|a-0.5b|`.
   - `fun normalizedBpmCost(fromBpm: Float, toBpm: Float, maxBpmDelta: Float = 12f, allowHalfDoubleTime: Boolean = true): Float` â€” invalid -> `0.5f`; else `(effectiveBpmDelta / maxBpmDelta.coerceAtLeast(1f)).coerceIn(0f, 1f)`.
3. `CamelotWheelTest.kt` (JUnit 5): cover parse valid/invalid, wrap-around `12A <-> 1A` (`1`), relative `8A <-> 8B` (`1`), diagonal `6B <-> 7A` (`2`), opposite `1A <-> 7A` (`6`), null (`3`), half/double BPM (`70 <-> 140` = `0f`), invalid BPM edge cases.

**GUARDRAILS:**
- Do NOT touch any existing files or Gradle scripts. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.domain.CamelotWheelTest" --max-workers=2 --console=plain
```

---

## M1.2 â€” SmartReorderEngine & Auto-Mix Guardrails
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.2)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/CamelotWheel.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/SmartReorderEngine.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/MixGuardrails.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/domain/SmartReorderEngineTest.kt`

**SPEC:**
1. `SmartReorderEngine.kt` (pure Kotlin):
   - `data class ReorderedResult(val orderedSongIds: List<String>, val averageTransitionScore: Float, val pairScores: List<Float>)`
   - `fun transitionCost(from: TrackAudioProfile, to: TrackAudioProfile, config: SmartReorderConfig, targetEnergy: Float? = null): Float` â€” weighted sum of `CamelotWheel.normalizedBpmCost`, `CamelotWheel.normalizedKeyCost`, and energy delta (either `abs(to.energy - targetEnergy)` when `targetEnergy != null` or `abs(from.energy - to.energy)`).
   - `fun reorder(tracks: List<TrackAudioProfile>, config: SmartReorderConfig = SmartReorderConfig(), anchorFirstTrack: Boolean = false): ReorderedResult`:
     - Handle empty / 1-item / 2-item lists safely without crashing.
     - Keep unanalyzed tracks (bpm <= 0f) cleanly placed at the end or matched softly without NaN.
     - `SMOOTH`: greedy nearest-neighbor starting from median-energy track (or index 0 if `anchorFirstTrack`), then run a fast 2-opt local swap refinement pass (capped at 200 iterations) to minimize total chain cost.
     - `BUILD`: target energy curve linearly ascending `0.2f -> 0.95f` across indices; pick lowest-energy start (unless anchored), greedy select balancing transition smoothness + closeness to target energy.
     - `WIND_DOWN`: linear descending target energy `0.95f -> 0.15f`.
     - `WAVE_ARC`: wave target curve per position (`Hook 0.50 -> Build 0.72 -> Peak 0.95 -> Breather 0.35 -> Higher Peak 1.00`, repeating smoothly via cosine/piecewise interpolation for any playlist length >= 5).
     - `averageTransitionScore`: `1f - mean(pairCosts)` clamped `0f..1f`.
2. `MixGuardrails.kt` (pure Kotlin):
   - `data class PlaybackContext(val isAlbumOrder: Boolean, val folderPath: String?, val genre: String?, val durationMs: Long)`
   - `fun shouldBypassMix(ctx: PlaybackContext): Boolean` â€” returns `true` if `isAlbumOrder`, or duration > 15 minutes (`900_000L`), or folder/genre matches case-insensitive podcast/audiobook/speech/spoken keywords.
3. `SmartReorderEngineTest.kt` (JUnit 5): verify deterministic output, all songIds preserved with no duplicates/drops, `SMOOTH` beats random order on harmonic/BPM cost, `BUILD` trends upward in energy, `WIND_DOWN` trends downward, `WAVE_ARC` creates peak-breather-peak dip, `anchorFirstTrack = true` preserves index 0, and `MixGuardrails` tests.

**GUARDRAILS:**
- Pure Kotlin only; zero Android/Room imports. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.domain.SmartReorderEngineTest" --max-workers=2 --console=plain
```

---

## M1.3 â€” Isolated `DjDatabase` (Room) & Hilt `DjModule`
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.3)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/di/AppModule.kt` (check Hilt `@InstallIn` & qualifier conventions only)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjEntities.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDatabase.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/di/DjModule.kt`

**SPEC:**
1. `DjEntities.kt`:
   - `@Entity(tableName = "track_analysis") data class TrackAnalysisEntity(@PrimaryKey val songId: String, val fileHash: String, val bpm: Float, val camelotKey: String?, val energy: Float, val lufs: Float, val durationMs: Long, val introEndMs: Long, val outroStartMs: Long, val peakDropMs: Long, val waveformPeaksCsv: String, val analyzedAtMs: Long, val isUserOverridden: Boolean = false)` + mapper `toDomain(): TrackAudioProfile` (parses CSV safely).
   - `@Entity(tableName = "custom_transitions", primaryKeys = ["fromSongId", "toSongId"]) data class CustomTransitionEntity(val fromSongId: String, val toSongId: String, val preset: String, val overlapBars: Int, val fromOutroOffsetMs: Long, val toIntroOffsetMs: Long, val beatMatchEnabled: Boolean, val bassSwapEnabled: Boolean, val updatedAtMs: Long)`
   - `@Entity(tableName = "discovery_feedback") data class DiscoveryFeedbackEntity(@PrimaryKey val trackKey: String, val title: String, val artist: String, val bucket: String, val action: String, val previewUrl: String?, val artworkUrl: String?, val reason: String, val createdAtMs: Long)` (`action` = `"KEEP"` or `"PASS"`).
   - `@Entity(tableName = "device_mix_profiles") data class DeviceMixProfileEntity(@PrimaryKey val deviceKey: String, val deviceName: String, val mixEnabled: Boolean, val defaultPreset: String, val bassSwapEnabled: Boolean, val beatMatchEnabled: Boolean, val targetLufs: Float)`
2. `DjDaos.kt`:
   - `TrackAnalysisDao`: `observeAll(): Flow<List<TrackAnalysisEntity>>`, `getBySongIds(ids: List<String>): List<TrackAnalysisEntity>`, `getBySongId(id: String): TrackAnalysisEntity?`, `upsert(entity: TrackAnalysisEntity)`, `upsertAll(entities: List<TrackAnalysisEntity>)`, `deleteMissing(existingIds: List<String>)`.
   - `CustomTransitionDao`: `getTransition(fromId: String, toId: String): CustomTransitionEntity?`, `observeForFromSong(fromId: String): Flow<List<CustomTransitionEntity>>`, `upsert(entity: CustomTransitionEntity)`, `delete(fromId: String, toId: String)`.
   - `DiscoveryFeedbackDao`: `observeWishlist(): Flow<List<DiscoveryFeedbackEntity>>` (where `action = 'KEEP'`), `getAllRecent(limit: Int = 200): List<DiscoveryFeedbackEntity>`, `upsert(entity: DiscoveryFeedbackEntity)`, `delete(trackKey: String)`.
   - `DeviceMixProfileDao`: `getByDevice(deviceKey: String): DeviceMixProfileEntity?`, `observeAll(): Flow<List<DeviceMixProfileEntity>>`, `upsert(entity: DeviceMixProfileEntity)`.
3. `DjDatabase.kt`:
   - `@Database(entities = [...], version = 1, exportSchema = false) abstract class DjDatabase : RoomDatabase()` with `const val DB_NAME = "euphoria_dj.db"`.
4. `DjModule.kt`:
   - `@Module @InstallIn(SingletonComponent::class) object DjModule` providing `DjDatabase` (with `.fallbackToDestructiveMigration(true)`) and all 4 DAOs as `@Singleton`.

**GUARDRAILS:**
- NEVER modify `PixelPlayerDatabase.kt` or `AppModule.kt`. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:compileDebugKotlin --max-workers=2 --console=plain
```

---

## M1.4 â€” Pure-Kotlin PCM DSP Analyzers (BPM, Key, LUFS, Cues, Peaks)
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.4)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/FftMath.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/PcmTrackAnalyzer.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/dsp/PcmTrackAnalyzerTest.kt`

**SPEC:**
1. `FftMath.kt` (pure Kotlin, zero native/NDK deps):
   - Iterative radix-2 Cooley-Tukey `fun fft(real: FloatArray, imag: FloatArray)` (power-of-two length) + Hann window helper `fun applyHannWindow(frame: FloatArray)`.
2. `PcmTrackAnalyzer.kt` (pure Kotlin, consumes downsampled mono `FloatArray` PCM in `-1f..1f` + `sampleRate: Int` e.g. `22050`):
   - `data class RawAudioAnalysis(val bpm: Float, val camelotKey: CamelotKey?, val energy: Float, val lufs: Float, val introEndMs: Long, val outroStartMs: Long, val peakDropMs: Long, val waveformPeaks: List<Float>)`
   - `fun analyze(monoPcm: FloatArray, sampleRate: Int, durationMs: Long, peakBins: Int = 200): RawAudioAnalysis`:
     - **BPM:** Spectral flux / energy onset envelope (hop 512) -> autocorrelation across lag range corresponding to `70..175 BPM` -> parabolic peak interpolation -> octave folding into `75..165 BPM`.
     - **Camelot Key:** 4096-point FFT frames (sampled evenly across middle 60% of track to skip intros) -> map frequency bins `65Hz..2000Hz` into 12 pitch classes (C..B) -> correlate with Krumhansl-Schmuckler major/minor profiles -> map winning root+mode directly to standard Camelot Wheel (`1A`..`12B`, e.g., `A minor = 8A`, `C major = 8B`, `D minor = 7A`, `F major = 7B`).
     - **Energy & Loudness:** Integrated RMS converted to approximate LUFS (`20 * log10(rms) - 0.691f`, clamped `-40f..-3f`, default `-14f` on silence) and normalized perceptual energy `0f..1f`.
     - **Cue Points:** Scan 250ms RMS windows: `introEndMs` = first sustained window >= 35% of track median RMS (clamped `0..min(30_000L, duration/3)`); `outroStartMs` = last sustained window >= 30% of median RMS (clamped `duration*2/3..duration`); `peakDropMs` = start of highest-energy 8-second window.
     - **Waveform Peaks:** Downsample `monoPcm` into exactly `peakBins` (200) normalized max-abs floats in `0f..1f`.
     - Handle empty / very short (<2s) / all-zero PCM safely without NaN or exceptions.
3. `PcmTrackAnalyzerTest.kt` (JUnit 5):
   - Generate synthetic 120 BPM click track (20 seconds at 22050 Hz) -> assert detected BPM within `Â±3 BPM` of `120f`.
   - Generate synthetic C major triad chord (`C4+E4+G4` sine waves) -> assert detected key is `8B` (C major).
   - Generate track with 5s silence intro, loud middle, 5s silence outro -> assert `introEndMs` near `5000ms` (Â±1000ms), `outroStartMs` near `duration - 5000ms` (Â±1000ms), and `waveformPeaks.size == 200`.
   - Assert silent/empty array returns safe non-NaN defaults.

**GUARDRAILS:**
- Pure Kotlin only; no Android imports. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.dsp.PcmTrackAnalyzerTest" --max-workers=2 --console=plain
```

---

## M1.5 â€” Android PCM Decoder, `TrackAnalysisWorker` & `DjAnalysisRepository`
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.5)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/PcmTrackAnalyzer.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/data/database/SongEntity.kt` (exact song ID / file path / contentUri fields)
- `app/src/main/java/com/lostf1sh/pixelplayeross/data/repository/MusicRepository.kt` (method to read local songs)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/analysis/AndroidPcmDecoder.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/analysis/TrackAnalysisWorker.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/analysis/DjAnalysisRepository.kt`

**SPEC:**
1. `AndroidPcmDecoder.kt`:
   - `data class DecodedMonoPcm(val samples: FloatArray, val sampleRate: Int, val durationMs: Long)`
   - Uses `MediaExtractor` + `MediaCodec` to decode a local file path or content URI into mono `FloatArray` decimated to `<= 22050 Hz` (cap decoding at first 4 minutes to bound RAM to ~20MB per track on 8GB/midrange phones).
   - Always releases `MediaCodec` and `MediaExtractor` in `finally`; returns `null` gracefully on unsupported/corrupt files.
2. `TrackAnalysisWorker.kt` (`@HiltWorker`):
   - Extends `CoroutineWorker`; injects `DjAnalysisRepository`.
   - Processes unanalyzed local songs sequentially on `Dispatchers.Default` in small batches (reporting progress via `setProgress(workDataOf("done" to i, "total" to total))`), skipping tracks already cached with matching `fileHash` (`"${durationMs}_${fileSizeOrPath.hashCode()}"`).
   - Enqueue helper `companion object { fun enqueue(workManager: WorkManager) }` using `ExistingWorkPolicy.KEEP` and unique work name `"euphoria_track_analysis"`.
3. `DjAnalysisRepository.kt` (`@Singleton`):
   - Injects `TrackAnalysisDao`, `MusicRepository`, `AndroidPcmDecoder`, `PcmTrackAnalyzer`, `WorkManager`.
   - Exposes `observeProfiles(): Flow>`, `getProfilesForSongs(songIds: List<String>): Map<String, TrackAudioProfile>`, `analyzeSongNow(songId: String, uriOrPath: String, durationMs: Long): TrackAudioProfile?`, `triggerBackgroundScan()`, and `saveManualBpmOrKeyOverride(songId: String, bpm: Float?, key: CamelotKey?)` (sets `isUserOverridden = true`).

**GUARDRAILS:**
- Verify exact field names from `SongEntity.kt` and `MusicRepository.kt` before writing. Do NOT modify upstream files. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:compileDebugKotlin --max-workers=2 --console=plain
```

---

## M1.6 â€” Playlist Smart Reorder Flow Mode UI & BPM/Key Badges
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M1.6)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/SmartReorderEngine.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/analysis/DjAnalysisRepository.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/viewmodel/PlaylistViewModel.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/screens/PlaylistDetailScreen.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/SmartReorderBottomSheet.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/DjTrackBadges.kt`
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/viewmodel/PlaylistViewModel.kt` (minimal additive hook)
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/screens/PlaylistDetailScreen.kt` (minimal additive hook)

**SPEC:**
1. `DjTrackBadges.kt`: compact Material 3 Expressive pill composables (`BpmKeyBadgeRow(bpm: Float?, camelotKey: CamelotKey?)`) styled with amber BPM pill + violet/rose Camelot pill.
2. `SmartReorderBottomSheet.kt`: ModalBottomSheet offering the 4 Flow Modes (`Smooth`, `Build`, `Wind-Down`, `Wave Arc`) with 1-line descriptions, a "Scan Unanalyzed Tracks" progress banner if any playlist tracks lack BPM/key, an "Anchor first song" toggle, and an **Apply Smart Reorder** primary button.
3. Minimal hook in `PlaylistViewModel`: inject `DjAnalysisRepository` and `SmartReorderEngine`, expose `djProfiles: StateFlow>`, and add `smartReorderPlaylist(playlistId: String, config: SmartReorderConfig, anchorFirst: Boolean)` that calls PixelPlayer's existing playlist reorder persistence method.
4. Minimal hook in `PlaylistDetailScreen`: add a **Smart Reorder** action in the playlist toolbar/menu opening `SmartReorderBottomSheet`, and render `BpmKeyBadgeRow` subtly on tracks that have scanned data.

**GUARDRAILS:**
- Keep edits to `PlaylistViewModel.kt` and `PlaylistDetailScreen.kt` surgical (additive only, do not refactor existing playlist features). Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:assembleDebug -Ppixelplayer.enableAbiSplits=false --max-workers=2 --console=plain
```
*(Install APK on device, open a playlist, tap Smart Reorder, run scan, confirm BPM/Key badges appear and order updates.)*

---

# MILESTONE 2 â€” EUPHORIA DJ & 70/20/10 DISCOVERY (`deepseek-flash`)

## M2.1 â€” Cooldown Shield, Nostalgia Injector & Cacheable Library Manifest
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M2.1)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/ListeningMemory.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/LibraryManifestBuilder.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/ai/LibraryManifestBuilderTest.kt`

**SPEC:**
1. `ListeningMemory.kt` (pure Kotlin):
   - `data class TrackPlaySignal(val songId: String, val title: String, val artist: String, val genre: String?, val profile: TrackAudioProfile?, val playCount30d: Int, val skipCount30d: Int, val lastPlayedAtMs: Long?)`
   - `data class CooldownFilterResult(val eligible: List<TrackPlaySignal>, val cooledDownIds: Set<String>, val nostalgiaGems: List<TrackPlaySignal>)`
   - `fun evaluateMemory(tracks: List<TrackPlaySignal>, nowMs: Long, cooldownDays: Int = 8, nostalgiaDays: Int = 30): CooldownFilterResult`:
     - **Cooldown Shield:** mark track cooled down if `playCount30d >= 4` AND `lastPlayedAtMs` within `cooldownDays` (unless total eligible drops below 8 tracks, in which case gracefully relax oldest-played first).
     - **Nostalgia Gems:** tracks with `playCount30d == 0` (or `lastPlayedAtMs` older than `nostalgiaDays`) and low skip rate (`skipCount30d <= 2`).
2. `LibraryManifestBuilder.kt` (pure Kotlin):
   - Builds a **strictly deterministic, sorted, compact pipe-delimited library prefix** (`id|title|artist|bpm|key|energy`) sorted by `songId` so DeepSeek's automatic prefix prompt caching hits 95%+ across calls.
   - Caps manifest cleanly (e.g., top 1,500 tracks prioritized by analyzed + non-skipped) with exact token-budget estimate.
   - Builds separate dynamic suffix prompt containing: user vibe prompt, cooldown exclusions, nostalgia candidates, recent Keep/Pass discovery feedback, and strict JSON schema instructions for both **Wave-Arc Local Mix** and **70/20/10 Discovery**.
3. `LibraryManifestBuilderTest.kt` (JUnit 5): verify identical static prefix string across two calls with different moods/timestamps (proving cache stability), cooldown relaxation on small libraries, and nostalgia gem selection.

**GUARDRAILS:**
- Pure Kotlin only. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.ai.LibraryManifestBuilderTest" --max-workers=2 --console=plain
```

---

## M2.2 â€” `DeepSeekDjClient` (`deepseek-flash` API + Key Storage)
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M2.2)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/LibraryManifestBuilder.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/di/NetworkModule.kt` (check existing OkHttpClient DI)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DjAiModels.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DjApiKeyStore.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DeepSeekDjClient.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/ai/DeepSeekDjClientTest.kt`

**SPEC:**
1. `DjAiModels.kt` (`@Serializable` via `kotlinx.serialization`):
   - `WaveArcPlanResponse(val setTitle: String, val vibeSummary: String, val tracks: List<WaveArcTrackPick>)` where `WaveArcTrackPick(val songId: String, val phase: String, val transitionCue: String)` (`phase` in `HOOK/BUILD/PEAK/BREATHER`).
   - `DiscoveryCrateResponse(val crateTitle: String, val recommendations: List<AiDiscoveryPick>)` where `AiDiscoveryPick(val title: String, val artist: String, val bucket: String, val targetBpm: Int?, val moodReason: String)` (`bucket` in `DNA_70/BRIDGE_20/WILDCARD_10`).
2. `DjApiKeyStore.kt`: stores user's DeepSeek API key + base URL (`https://api.deepseek.com/v1/chat/completions`, default model `"deepseek-flash"`) locally in `SharedPreferences` / DataStore (never hardcoded in code or logs).
3. `DeepSeekDjClient.kt`:
   - Uses `OkHttpClient` + `kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }`.
   - Places static library manifest in the `system` message (maximizing automatic prefix caching) and dynamic task instructions in the `user` message.
   - Sets `"response_format": { "type": "json_object" }`.
   - Supports `enableThinking: Boolean` (off by default for snappy DJ sets; optional on for deep crate-digging).
   - Strips accidental markdown code fences before JSON decoding and returns typed `Result<T>` with clean offline/auth/rate-limit errors.
4. `DeepSeekDjClientTest.kt` (JUnit 5): test JSON parsing with clean JSON, fenced JSON, unknown keys, missing API key error, and verify system-message prefix structure.

**GUARDRAILS:**
- Never log the API key. Do NOT modify `NetworkModule.kt`. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.ai.DeepSeekDjClientTest" --max-workers=2 --console=plain
```

---

## M2.3 â€” Zero-Hallucination Track Verifier & 30s Preview Resolver
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M2.3)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DjAiModels.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/TrackPreviewVerifier.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/ai/TrackPreviewVerifierTest.kt`

**SPEC:**
1. `TrackPreviewVerifier.kt`:
   - `data class VerifiedDiscoveryTrack(val trackKey: String, val title: String, val artist: String, val album: String?, val bucket: String, val moodReason: String, val previewUrl: String?, val artworkUrl: String?, val bpm: Int?)`
   - Queries free public **iTunes Search API** (`https://itunes.apple.com/search?media=music&entity=song&limit=5&term=...`) with fallback to public **Deezer Search API** (`https://api.deezer.com/search?limit=5&q=...`) using `OkHttpClient` on `Dispatchers.IO`.
   - Fuzzy-normalizes title + artist (lowercase, strips `(feat. ...)`, punctuation) and requires a strict match threshold so hallucinated AI songs are **silently dropped** instead of shown to the user.
   - Runs verification concurrently with `Semaphore(4)` so 12â€“15 picks verify in ~1.5 seconds without getting rate-limited.
   - Deduplicates against songs already in the user's local library and previously `PASS`ed tracks.
2. `TrackPreviewVerifierTest.kt` (JUnit 5): unit-test normalization, fuzzy match acceptance/rejection (hallucinated title rejected), duplicate filtering, and iTunes/Deezer JSON parsing using fixture strings (no live internet required in tests).

**GUARDRAILS:**
- Keep tests 100% offline/deterministic using fixture JSON. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.ai.TrackPreviewVerifierTest" --max-workers=2 --console=plain
```

---

## M2.4 â€” `EuphoriaDjRepository` (Wave-Arc + 70/20/10 Discovery + Feedback)
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M2.4)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/LibraryManifestBuilder.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DeepSeekDjClient.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/TrackPreviewVerifier.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/data/stats/PlaybackStatsRepository.kt` (read play/skip stats method signatures only)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/EuphoriaDjRepository.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/ai/EuphoriaDjRepositoryTest.kt`

**SPEC:**
1. `EuphoriaDjRepository.kt` (`@Singleton`):
   - `suspend fun generateWaveArcSet(vibePrompt: String, cooldownEnabled: Boolean, targetCount: Int = 12): Result<WaveArcSession>`:
     - Pulls local tracks + `TrackAnalysisDao` profiles + `PlaybackStatsRepository` play/skip history.
     - Applies `ListeningMemory.evaluateMemory`.
     - If DeepSeek API key is configured & online: asks `DeepSeekDjClient` to select & sequence local `songId`s (dropping any unknown IDs, then polishing order with `SmartReorderEngine(FlowMode.WAVE_ARC)`).
     - **Offline Fallback:** If offline or no API key is set, builds a pure-local `WaveArcSession` using `SmartReorderEngine(FlowMode.WAVE_ARC)` + Nostalgia injection + deterministic local transition cues so the screen ALWAYS works offline.
   - `suspend fun fetchDiscoveryCrate(vibePrompt: String, deepThinking: Boolean = false): Result<List<VerifiedDiscoveryTrack>>`:
     - Calls `DeepSeekDjClient` with 70/20/10 bucket quotas (`7 DNA / 2 Bridge / 1 Wildcard` or `10 / 3 / 2`), runs `TrackPreviewVerifier`, and filters out local/passed tracks.
   - `suspend fun recordDiscoveryAction(track: VerifiedDiscoveryTrack, keep: Boolean)` -> saves to `DiscoveryFeedbackDao` (`KEEP` = wishlist, `PASS` = negative taste signal).
   - `fun observeWishlist(): Flow<List<DiscoveryFeedbackEntity>>`.
2. `EuphoriaDjRepositoryTest.kt` (JUnit 5 + MockK): test offline fallback produces valid Wave-Arc session, invalid AI `songId`s are dropped, and Keep/Pass persists to DAO.

**GUARDRAILS:**
- Do NOT modify `PlaybackStatsRepository.kt`. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.ai.EuphoriaDjRepositoryTest" --max-workers=2 --console=plain
```

---

## M2.5 â€” Euphoria DJ Hub UI (`Wave Arc` + `70/20/10 Discovery` + 30s Preview)
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M2.5)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/EuphoriaDjRepository.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/DjApiKeyStore.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/navigation/AppNavigation.kt` (route pattern only)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/EuphoriaDjViewModel.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/WaveArcGraphCard.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/EuphoriaDjScreen.kt`
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/navigation/AppNavigation.kt` (register `euphoria_dj` route + entry point)

**SPEC:**
1. `EuphoriaDjViewModel.kt` (`@HiltViewModel`):
   - Manages `uiState: StateFlow<EuphoriaDjUiState>` (vibe prompt, cooldown toggle, deep-thinking toggle, active `WaveArcSession`, discovery list, wishlist count, loading/error states, currently playing 30s preview trackKey).
   - Owns a dedicated lightweight `ExoPlayer` instance solely for 30-second discovery previews (auto-pauses on `onCleared()` or when user taps another preview).
   - Actions: `generateWaveArc()`, `refreshDiscovery()`, `togglePreview(track)`, `keepTrack(track)`, `passTrack(track)`, `saveApiKey(key)`, `playWaveArcQueue()` (hands ordered `songId`s to PixelPlayer's queue controller).
2. `WaveArcGraphCard.kt`: Dark Material 3 Expressive card with a Compose `Canvas` drawing the smooth glowing amber-to-magenta-to-violet energy curve across `Hook â†’ Build â†’ Peak â†’ Breather â†’ Peak`, plotting track dots with BPM/Camelot labels and a `Smart Reorder â€¢ Cooldown ON` pill toggle.
3. `EuphoriaDjScreen.kt`:
   - Top bar: `Euphoria DJ` + `DeepSeek Flash` pill + Settings icon (opens clean API key dialog).
   - Vibe prompt chip + `Edit Prompt` dialog + `Play Wave Mix` button.
   - `WaveArcGraphCard`.
   - `70 / 20 / 10 Discovery` section with color-coded pills (`70% DNA` green, `20% Bridge` amber, `10% Wildcard` violet), album art via Coil, 1-line `moodReason`, `30s Preview` play/stop pill, Heart (`Keep`), and `X` (`Pass`).
   - Bottom `DeepSeek DJ` cue card + Wishlist drawer/sheet toggle.

**GUARDRAILS:**
- Minimal additive route registration in `AppNavigation.kt`. Do NOT rewrite existing navigation screens. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:assembleDebug -Ppixelplayer.enableAbiSplits=false --max-workers=2 --console=plain
```

---

# MILESTONE 3 â€” DUAL-DECK BEAT-MATCHED AUTO-MIX & VISUAL MIX EDITOR

### M3 Wavelet-Safe Audio Rules (MANDATORY, LOCKED)
All M3 dual-deck audio code MUST enforce these constraints:
- **Single shared `audioSessionId`** across Deck A and Deck B so external system EQs (Wavelet) never drop out or rebind during crossfades.
- **Attenuate-only `-14 LUFS` loudness normalization** (never boost above 0 dB) to preserve clean headroom when two tracks overlap.
- **Subtractive-only Bass-Swap EQ** (cut outgoing low end below 180 Hz; never apply positive EQ gain) to prevent kick clashes and limiter pumping.

## M3.1 â€” Pure-Kotlin Biquad Filter DSP Math & `BassSwapCurve`
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M3.1)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/domain/DjModels.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BiquadFilter.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BassSwapCurve.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/dsp/BiquadAndCurveTest.kt`

**SPEC:**
1. `BiquadFilter.kt` (pure Kotlin, Audio EQ Cookbook formulas, zero heap allocation inside `processSample`):
   - Supports `BYPASS`, `HIGH_PASS` (removes bass from outgoing deck cleanly), and `LOW_PASS` (smooth filter sweeps).
   - `fun updateCoefficients(mode: FilterMode, cutoffHz: Float, sampleRate: Int, q: Float = 0.7071f)` (clamps cutoff to `20f..(sampleRate * 0.45f)`).
   - Stereo state (`x1L, x2L, y1L, y2L` and right channel equivalents) with `fun processStereoInPlace(samples: FloatArray, frameCount: Int)` and `fun reset()`.
2. `BassSwapCurve.kt` (pure Kotlin):
   - `data class DeckMixPoint(val outgoingGain: Float, val incomingGain: Float, val outgoingHpfHz: Float, val incomingHpfHz: Float)`
   - `fun evaluate(preset: TransitionPreset, progress: Float, bassSwapEnabled: Boolean): DeckMixPoint` (`progress` clamped `0f..1f`):
     - Equal-power gain curves (`cos(p * PI/2)` / `sin(p * PI/2)`) for `AUTO` and `BLEND`; delayed quick cut at `0.85f` for `SLAM`; linear fade for `FADE`; dramatic HPF rise sweep on outgoing + clean drop-in on incoming for `RISE`.
     - When `bassSwapEnabled == true`: outgoing HPF sweeps smoothly from `20Hz -> 240Hz` across `progress 0.35..0.55`, while incoming starts with HPF at `240Hz` and drops cleanly to `20Hz` right at `0.50` (center bass swap, preventing muddy overlapping kicks).
   - `fun computeOverlapDurationMs(bpm: Float, bars: Int): Long` â€” `(bars * 4 * (60_000.0 / bpm.coerceIn(60f, 200f))).toLong().coerceIn(2_000L, 20_000L)`.
3. `BiquadAndCurveTest.kt` (JUnit 5):
   - Feed 60Hz sine wave into `HIGH_PASS(250Hz)` -> assert output RMS attenuated by >12dB.
   - Feed 2000Hz sine wave into `HIGH_PASS(250Hz)` -> assert output RMS passes within Â±1.5dB.
   - Assert zero NaN/Infinity across 10,000 samples and smooth parameter updates.
   - Test `BassSwapCurve.evaluate` endpoints (`progress = 0f` -> outgoing 1f/incoming 0f; `progress = 1f` -> outgoing 0f/incoming 1f) and bass-swap midpoint handoff.

**GUARDRAILS:**
- Pure Kotlin DSP math ONLY. Zero Media3 or Compose imports. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.dsp.BiquadAndCurveTest" --max-workers=2 --console=plain
```

---

## M3.2 â€” Media3 `BassSwapAudioProcessor`
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M3.2)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BiquadFilter.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/BassSwapAudioProcessor.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/player/BassSwapAudioProcessorTest.kt`

**SPEC:**
1. `BassSwapAudioProcessor.kt` (`@UnstableApi`, extends `androidx.media3.common.audio.BaseAudioProcessor`):
   - Accepts `C.ENCODING_PCM_16BIT` (1 or 2 channels; passes through untouched for >2 channels).
   - Thread-safe real-time control via `@Volatile` fields: `setFilterTarget(hpfCutoffHz: Float, linearGain: Float)` and `resetToNeutral()`.
   - Smooths gain & cutoff per buffer (or per 64-sample block) to eliminate zipper noise/clicks.
   - Zero object allocations inside `queueInput(inputBuffer: ByteBuffer)` (reuses pre-allocated `FloatArray` scratch buffer).
   - Soft-clips output to `-1f..1f` before converting back to `Short` PCM16 so loud bass boosts never wrap/distort.
2. `BassSwapAudioProcessorTest.kt` (JUnit 5): configure `AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)`, pass PCM16 `ByteBuffer`, verify neutral bypass matches input (Â±1 LSB), verify HPF attenuates low-frequency PCM16 sine wave, and verify gain scaling without overflow.

**GUARDRAILS:**
- Do NOT wire into `MusicService` or Compose yet. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.player.BassSwapAudioProcessorTest" --max-workers=2 --console=plain
```

---

## M3.3 â€” `DualDeckMixEngine` (2-Deck ExoPlayer + Tempo Nudge + LUFS)
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M3.3)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/BassSwapAudioProcessor.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BassSwapCurve.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/data/service/player/TransitionController.kt` (read only to understand existing deck handoff conventions)

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/MixPlanCalculator.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/DualDeckMixEngine.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/player/MixPlanCalculatorTest.kt`

**SPEC:**
1. `MixPlanCalculator.kt` (pure Kotlin, unit-testable):
   - `data class ActiveMixPlan(val triggerAtMs: Long, val incomingStartMs: Long, val overlapMs: Long, val preset: TransitionPreset, val incomingStartSpeed: Float, val outgoingLufsGain: Float, val incomingLufsGain: Float, val bassSwapEnabled: Boolean)`
   - Combines `TrackAudioProfile` (from/to) + optional `CustomTransitionEntity` override:
     - Computes `outgoingLufsGain` / `incomingLufsGain` toward `-14f LUFS` target (clamped `0.25f..1.5f`).
     - Computes `incomingStartSpeed`: if `beatMatchEnabled` and both BPMs valid, calculates ratio (including half/double match) clamped safely within `0.92f..1.08f` (never chipmunk vocals); otherwise `1.0f`.
     - Computes `triggerAtMs` (`outroStartMs - overlapMs`, never earlier than 60% of track) and `incomingStartMs` (`introEndMs` + any custom offset, clamped `>= 0`).
2. `DualDeckMixEngine.kt`:
   - Holds references to primary & secondary `ExoPlayer` decks (each built with `DefaultRenderersFactory` injecting its own `BassSwapAudioProcessor`).
   - Exposes `mixHudState: StateFlow<LiveMixHudState>` (`isMixing`, `secondsToNextMix`, `nextSongId`, `activePreset`, `bassSwapActive`, `aiCueText`).
   - Runs a lightweight 50ms coroutine tick loop ONLY while a mix window is approaching/active:
     - Pre-buffers incoming deck 8 seconds before `triggerAtMs` at `incomingStartMs`, muted.
     - During overlap (`progress 0f..1f`), applies `BassSwapCurve.evaluate(...)` to both `BassSwapAudioProcessor` instances and multiplies by LUFS gain.
     - Ramps incoming deck `PlaybackParameters(speed, pitch = 1.0f)` smoothly back to `1.0f` over the first 4 seconds after handoff completes.
   - Respects `MixGuardrails.shouldBypassMix(...)` and cleanly cancels/resets both processors on manual seek, skip, or pause.
3. `MixPlanCalculatorTest.kt` (JUnit 5): verify LUFS gain math, tempo nudge clamping (`0.92f..1.08f`), half/double time matching, custom transition overrides, and short-track safety bounds.

**GUARDRAILS:**
- Do NOT edit `MusicService.kt` or UI yet. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.player.MixPlanCalculatorTest" --max-workers=2 --console=plain
```

---

## M3.4 â€” Service Hook & Now Playing Live Mix HUD
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M3.4)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/DualDeckMixEngine.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/data/service/MusicService.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/viewmodel/PlaybackStateHolder.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/NowPlayingMixBanner.kt`
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/data/service/MusicService.kt` (feature-flagged `djMixModeEnabled` hook into `DualDeckMixEngine`)
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/viewmodel/PlaybackStateHolder.kt` (expose `liveMixHudState` + `toggleDjMixMode()`)

**SPEC:**
1. Wire `DualDeckMixEngine` into `MusicService` strictly behind a user toggle (`djMixModeEnabled`, defaulting `false` on first boot so vanilla playback is 100% protected if toggled off). When enabled, delegate upcoming-track transitions to `DualDeckMixEngine`; when disabled, use PixelPlayer's original path untouched.
2. `NowPlayingMixBanner.kt`:
   - Sleek dark Material 3 Expressive pill banner (`NEXT MIX IN 0:12 â€¢ BASS SWAP`, incoming track thumbnail + title + BPM/Camelot badges, tap to open Mix Editor for this song pair).
   - Compact translucent `AI DJ` sparkle cue card directly underneath when an AI DJ transition cue exists.
   - Attach cleanly inside PixelPlayer's existing Now Playing controls container without altering existing seekbar/buttons.

**GUARDRAILS:**
- Keep `MusicService.kt` edits minimal and reversible behind the toggle. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:assembleDebug -Ppixelplayer.enableAbiSplits=false --max-workers=2 --console=plain
```
*(Install APK, enable Mix Mode, play two analyzed tracks, confirm zero audio clicks, smooth bass swap, and countdown banner.)*

---

## M3.5 â€” Stacked Dual-Waveform Mix Editor Screen
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M3.5)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BassSwapCurve.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/navigation/AppNavigation.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/MixEditorViewModel.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/StackedWaveformCanvas.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/MixEditorScreen.kt`
- EDIT `app/src/main/java/com/lostf1sh/pixelplayeross/presentation/navigation/AppNavigation.kt` (register `mix_editor/{fromSongId}/{toSongId}` route)

**SPEC:**
1. `MixEditorViewModel.kt` (`@HiltViewModel`):
   - Loads `TrackAudioProfile` for both `fromSongId` and `toSongId` plus any saved `CustomTransitionEntity`.
   - Manages draft state: `preset`, `overlapBars` (`2, 4, 8`), `fromOutroOffsetMs`, `toIntroOffsetMs`, `beatMatchEnabled`, `bassSwapEnabled`, `hasUnsavedChanges`.
   - Includes a `previewTransition()` action that plays the last 6 seconds of Track A through the live transition into the first 6 seconds of Track B using `DualDeckMixEngine`, and `save()` persisting to `CustomTransitionDao`.
2. `StackedWaveformCanvas.kt`:
   - Jetpack Compose `Canvas` displaying top waveform (warm amber `#FFA726`) and bottom waveform (electric blue `#29B6F6`) over subtle vertical beat-grid lines.
   - Draws glowing magenta volume crossfade curves and cyan bass-swap EQ curves directly from `BassSwapCurve.evaluate(...)`.
   - Supports horizontal drag gestures (`pointerInput` + `detectHorizontalDragGestures`) on the top or bottom half to slide `fromOutroOffsetMs` / `toIntroOffsetMs` in real time, with centered `4 bars` dropdown pill and Play/Stop preview button.
3. `MixEditorScreen.kt`:
   - Top bar: `X`, `Mix Editor`, amber `Save` pill (enabled only when dirty).
   - Upper & lower track cards with album art, title, artist, BPM + Camelot pills.
   - `StackedWaveformCanvas`.
   - Bottom row: horizontal preset chips (`Auto`, `Blend`, `Rise`, `Fade`, `Slam`) + `Beat Match` and `Bass Swap` switches.

**GUARDRAILS:**
- Do NOT touch DSP classes or `MusicService`. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:assembleDebug -Ppixelplayer.enableAbiSplits=false --max-workers=2 --console=plain
```

---

# MILESTONE 4 â€” POWER-USER EUPHORIA POLISH

## M4.1 â€” Per-Device Mix Profiles & Optional Offline TTS DJ Drops
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M4.1)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/db/DjDaos.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/DualDeckMixEngine.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/AudioDeviceProfileManager.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ai/OfflineDjVoiceAnnouncer.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/ui/DeviceProfilesSheet.kt`

**SPEC:**
1. `AudioDeviceProfileManager.kt`: observes active output via `AudioManager.registerAudioDeviceCallback` (distinguishing Bluetooth device name/address, wired headset, and phone speaker) and loads/saves the matching `DeviceMixProfileEntity` automatically.
2. `OfflineDjVoiceAnnouncer.kt`: strictly opt-in (`voiceDropsEnabled = false` default). Uses Android `TextToSpeech` locally to speak short 1-sentence `transitionCue`s during breathers/wave peaks while temporarily ducking music decks to `0.35f` and restoring cleanly when speech finishes.
3. `DeviceProfilesSheet.kt`: compact settings bottom sheet listing detected devices, per-device Mix/BassSwap/Target-LUFS toggles, and the Voice Drops toggle.

**GUARDRAILS:**
- Never speak when `voiceDropsEnabled == false` or during a phone call. Always shut down `TextToSpeech` cleanly on release. Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:compileDebugKotlin --max-workers=2 --console=plain
```

---

## M4.2 â€” Highlight Party Drop Mode & Continuous Mix Exporter
**READ ONLY:**
- `EUPHORIA_PLAYBOOK.md` (header + M4.2)
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/data/analysis/AndroidPcmDecoder.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BiquadFilter.kt`
- `app/src/main/java/com/lostf1sh/pixelplayeross/dj/dsp/BassSwapCurve.kt`

**CREATE / EDIT:**
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/player/HighlightMixPlanner.kt`
- CREATE `app/src/main/java/com/lostf1sh/pixelplayeross/dj/export/ContinuousMixExporter.kt`
- CREATE `app/src/test/java/com/lostf1sh/pixelplayeross/dj/player/HighlightMixPlannerTest.kt`

**SPEC:**
1. `HighlightMixPlanner.kt`: given a playlist's `TrackAudioProfile`s, calculates a 75-second window centered around each track's `peakDropMs` (`start = max(introEndMs, peakDropMs - 15s)`, `end = min(outroStartMs, start + 75s)`) so Party/Highlight mode chains only the highest-euphoria segments with seamless bass swaps.
2. `ContinuousMixExporter.kt`: `WorkManager`-compatible offline exporter that streams consecutive decoded tracks through `BiquadFilter` + `BassSwapCurve` + LUFS gain leveling into a single continuous 16-bit stereo WAV (or MediaMuxer AAC `.m4a`) file written to `Music/EuphoriaMixes/` via `MediaStore`, reporting progress `0..100%`.
3. `HighlightMixPlannerTest.kt` (JUnit 5): verify window clamping for short tracks (<75s), early drops, and late drops.

**GUARDRAILS:**
- Stream chunk-by-chunk during export (never hold an entire playlist's raw PCM in memory). Do NOT run Gradle.

**VERIFY:**
```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.lostf1sh.pixelplayeross.dj.player.HighlightMixPlannerTest" --max-workers=2 --console=plain
```
