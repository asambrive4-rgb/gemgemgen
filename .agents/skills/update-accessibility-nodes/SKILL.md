---
name: update-accessibility-nodes
description: >-
  Gemini 앱(기본값, Google 앱 googlequicksearchbox 포함)이 업데이트되거나 자동화/계정 전환이
  실패할 때, 연결된 Android 기기(ADB)에서 앱 내 자동화 실패 진단 로그(automation_failure_logs.jsonl)와
  시스템 logcat/events를 먼저 수집·분석한 뒤, 새 채팅(Idle)·사이드바 열림·입력 중·전송 직후/기존 대화방·
  계정 전환 메뉴(Bento)·예외/태블릿 상태까지 전 시나리오를 A to Z 전수조사(uiautomator dump)하고,
  코드베이스(NodeDescriptors·NodeFinder·PromptAutomation·AccountSwitch·CoT)의 Fallback 체계와 오클릭 방어 규칙을
  일괄 패치·검증하는 워크플로우 스킬. (ChatGPT/Flow는 명시 요청 시에만 예외적으로 처리)
---

# Gemini '접근성' 노드 A to Z 전수조사·업데이트 스킬

이 스킬은 사용자가 *"접근성 노드 업데이트해줘"*, *"제미나이 UI 바뀐 것 같아"*, *"새 채팅/보내기/계정 전환 안 돼"*처럼 짧게 요청하더라도 **세부 화면을 일일이 되묻지 않고**, 연결된 Android 기기에서 **① 과거 자동화 실패 진단 로그(`automation_failure_logs.jsonl`) 및 시스템 `logcat`/`events`를 먼저 수집·분류**하고, **② Gemini의 모든 핵심 화면 상태를 한 번에 순회·실측(dump)**하여 **③ 실패 증거 + Live 실측 교차 검증으로 Fallback과 오클릭 방어 규칙까지 일괄 갱신·검증하는 A to Z 자동화 런북**입니다.

---

## 0. 핵심 UX 원칙 (반드시 지킬 것)

1. **기본값은 무조건 Gemini**
   - 앱 이름을 언급하지 않아도 *"접근성 노드 업데이트해줘"*처럼 요청하면 **확인 질문 없이 즉시 Gemini를 기본 대상으로 실행**합니다.
   - Gemini 실제 UI 트리의 대부분은 `com.google.android.apps.bard`가 아니라 **`com.google.android.googlequicksearchbox`** 패키지 하위의 `resource-id`로 노출됩니다. **두 패키지 버전을 모두 확인**합니다.
   - ChatGPT / Flow는 거의 사용하지 않는 보조 앱이므로, 사용자가 해당 앱 이름을 명시했을 때만 [부록 A]를 따릅니다.
2. **사용자 마이크로매니지먼트 제로 (One-Shot A to Z)**
   - *"사이드바 열어주세요"*, *"메시지 하나 보내주세요"*처럼 단계마다 멈춰 묻지 않습니다.
   - **최초 1회**만 환경 점검 결과와 *"화면을 직접 조작·덤프하며, 전송 직후(S4) 확인을 위해 짧은 테스트 프롬프트 1회 전송 및 계정 메뉴(S5) 열기/닫기(계정 변경 안 함)를 수행한다"*는 안내(및 다중 기기일 경우 대상 기기 선택 확인) 후 **S1~S6 전수조사 → 코드 대조 → 패치 → 국소 테스트 → 임시 파일 정리 → 결과 보고**까지 한 번에 완주합니다.
3. **추측 금지 & 실측 기반 다중 Fallback**
   - 임의 추측으로 View ID나 텍스트를 수정하지 않고, 반드시 이번 세션에서 수집한 XML 근거로만 수정합니다.
   - 단일 문자열 일치(`equals`)가 아니라 **우선순위 기반 다중 Fallback 체계**로 갱신합니다:
     1. **1순위**: 검증된 `resource-id` 또는 컨테이너 내부 구조 탐색
     2. **2순위**: 다중 키워드 후보군(한국어 + 영어, `.trim()`, `ignoreCase = true`)
     3. **3순위**: 상대 위치/좌표 Fallback (**오클릭 방지 가드 필수** — 예: `옵션 더보기`, `chat_mode_toggle`, `thread_item`, 마이크/음성/중지 제외)
   - 기존 레거시 Fallback은 새 실측으로 완전히 불필요함이 입증되지 않는 한 함부로 삭제하지 않고, **신규 1순위 + 구형 2순위** 구조를 유지합니다.
   - **임시 boolean 덧댐 금지 & 정책 레이어 중심 패치**: 새로운 예외·팝업·상태 분기를 `GeminiAccessibilityNodeFinder.kt`나 `GeminiPromptAutomation.kt`에 즉흥적 boolean 조건으로 덧붙이지 않고, 순수 Kotlin 정책 모듈(`GeminiScreenPolicy.kt`의 `GeminiScreenClassifier`, `GeminiPromptActionPlanner`, `GeminiNegativeInvariants`, `GeminiBlockingOverlayPolicy`, `GeminiToolbarRegionPolicy`)에 단일 규칙으로 통합한 뒤 단위 테스트로 고정합니다.
4. **동일 버전 내 계정별 A/B UI 공존 전제**
   - `com.google.android.apps.bard` / `googlequicksearchbox` 버전이 완전히 같아도 **계정마다 다른 사이드바 UI**가 섞여 노출됩니다.
     - **구형 UI**: 사이드바 상단 `'새 채팅'` + 하단 프로필 카드(내부에 `'설정'` 버튼 중첩)
     - **신규 Hydrogen UI**: 사이드바 `'에이전트'` + 하단 좌측 `'설정'` + 하단 우측 파란 `'채팅'` FAB
     - **신규 변형(태블릿 등에서 실측)**: `'에이전트'`는 없지만 하단 파란 `'채팅'` FAB만 노출
   - 한 계정만 보고 다른 UI 경로를 불필요하다고 단정·삭제하지 않고, **실측 가능 시 구형/신규 UI를 각각 확인**합니다.
5. **운용 환경 맥락 반영 (`docs/usage-environment.md`)**
   - 주 실행 기기(`RECEIVER`): 보통 스마트폰(예: 갤럭시 S25 FE, 세로/사이드바 닫힘 기본)
   - 보조/송신 기기(`SENDER`): 보통 태블릿(예: 갤럭시 탭 S7 FE, **세로 분할 창** 또는 사이드바 상시 열림 모드 가능)
   - 두 기기가 모두 연결되어 있으면 **수신 기기(스마트폰)를 기본 타깃**으로 삼되, 태블릿이 함께 있거나 사용자가 태블릿을 지정하면 S6(태블릿 분할 창/사이드바 변형/상시 열림)도 추가 실측합니다.
6. **실패 로그 우선 수집 & 증거 기반 진단**
   - Live `uiautomator dump`만으로는 간헐적 실패(특정 A/B UI, 한도 배너, 팝업 가림, OS 킬, 비정상 이탈)의 당시 화면을 재현하기 어렵습니다.
   - 반드시 연결된 기기의 앱 내 실패 진단 로그(`files/automation_failure_logs.jsonl`)와 시스템 `logcat`/`events`를 먼저 읽어 실패 원인을 **① UI 노드/식별자 변경형**, **② 타이밍/상태/복구 결함형**, **③ OS 킬/환경 요인형**으로 분류한 뒤 실측·패치합니다.
   - **OS 킬(`am_kill`, `Too many Binders`)이나 접근성 서비스 중단으로 발생한 실패는 노드 패치로 우회하려 들지 않고** 환경/메모리 정리 문제로 정확히 분리 보고합니다.

---

## 1. 대상 패키지 및 코드베이스 매핑

### 1.1 패키지 / 액티비티

| 대상 | 패키지명 | 비고 |
| :--- | :--- | :--- |
| **Gemini (런처)** | `com.google.android.apps.bard` | 메인 진입점 / 버전 확인 |
| **Google 앱 (실제 UI/View ID 호스트)** | `com.google.android.googlequicksearchbox` | 대부분의 `resource-id` 소속 패키지 |

### 1.2 전수 대조 대상 프로덕션/테스트 파일

실측 XML을 분석할 때 **아래 5개 핵심 파일을 모두 한 번에 대조**합니다(한 파일만 고쳐서 다른 경로가 깨지는 현상 방지):

| 영역 | 프로덕션 파일 | 관련 단위 테스트 |
| :--- | :--- | :--- |
| **View ID 단일 레지스트리** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiNodeDescriptors.kt` | `GeminiNodeDescriptorsTest.kt` |
| **순수 화면 상태/불변식/플래너 정책** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiScreenPolicy.kt` | `GeminiScreenPolicyTest.kt` |
| **노드 탐색/Fallback 어댑터** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiAccessibilityNodeFinder.kt` | `GeminiAccessibilityNodeFinderTest.kt` |
| **새 채팅/입력/복구 흐름** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiPromptAutomation.kt` | `AccessibilityPromptAutomationFailurePropagationTest.kt` |
| **계정 전환 라벨/좌표 계산** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiAccountSwitchPlanner.kt` | `GeminiAccountSwitchAutomationTest.kt` |
| **계정 전환 노드 탐색** | `app/src/main/java/com/example/gemgemgen/automation/android/GeminiAccountSwitchNodeFinder.kt` | `GeminiAccountSwitchAutomationTest.kt` |
| **실패 진단 로그 모델/저장소** | `app/src/main/java/com/example/gemgemgen/automation/domain/AutomationFailureDiagnosticLog.kt` | `AutomationFailureDiagnosticLogTest.kt` |
| **실패 스냅샷 수집기/로거** | `app/src/main/java/com/example/gemgemgen/automation/android/AndroidAutomationFailureLogger.kt` | `AccessibilityPromptAutomationFailurePropagationTest.kt` |
| *(CoT 실패 시)* 사고 단계 추출 | `GeminiCotNodeFinder.kt`, `GeminiCotExtractorAutomation.kt` | 관련 CoT 단위 테스트 |
| *(변경 시에만)* 강제 중지/최근 앱 | `GeminiAccessibilityService.kt`, `GoogleAppForceStopAutomation.kt` | `GoogleAppForceStopAutomationTest.kt` |

---

## 2. A to Z 실행 절차 (Runbook)

### 1단계: 환경 점검 & 임시 작업 폴더 생성 (1회 안내)

프로젝트 루트(`./`)를 더럽히지 않도록 **OS 임시 폴더**에 덤프를 수집합니다.

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$dumpDir = Join-Path $env:TEMP ("gemgemgen_a11y_" + (Get-Date -Format "yyyyMMdd_HHmmss"))
New-Item -ItemType Directory -Path $dumpDir -Force | Out-Null

# 1) 연결 기기 및 모델명 확인
& $adb devices -l

# 2) 대상 기기 지정 (연결 기기가 2대 이상이면 수신 스마트폰 우선 또는 사용자 확인)
$dev = "<DEVICE_ID>"

# 3) Gemini & Google 앱 버전 동시 확인
& $adb -s $dev shell dumpsys package com.google.android.apps.bard | Select-String "versionName"
& $adb -s $dev shell dumpsys package com.google.android.googlequicksearchbox | Select-String "versionName"

# 4) 현재 포커스 창·화면 잠금 여부 확인
& $adb -s $dev shell dumpsys window | Select-String "mCurrentFocus"
```

- 기기가 오프라인/잠금 상태라면 즉시 사용자에게 알리고 멈춥니다.
- 정상 연결 시 *"연결 기기(모델명) / Gemini·Google 앱 버전 확인 완료. 먼저 기기의 자동화 실패 진단 로그·시스템 로그를 수집·분석한 뒤, S1~S6 화면 상태를 자동 순회하며 덤프를 뜨겠습니다(테스트 프롬프트 1회 전송 포함, 계정은 변경하지 않음)."*라고 짧게 안내 후 **바로 2단계로 진입**합니다.
  - 단, 실제 사용자가 기기 화면을 조작 중이거나 민감 화면이 떠 있으면 동의를 구한 뒤 시작합니다.

---

### 2단계: 연결 기기 자동화 실패 진단 로그 & 시스템 `logcat` 수집·분석

연결된 기기(다중 기기면 수신 기기 + 타깃 기기 모두 권장)에서 **영구 저장된 실패 스냅샷 로그**와 **시스템 런타임/이벤트 로그**를 먼저 수집합니다.

```powershell
# 1) 앱 내 영구 실패 진단 로그(JSONL, 최근 최대 30건) 수집
$targetDevices = @($dev) # 다중 기기 점검 시 @($dev1, $dev2)
foreach ($d in $targetDevices) {
    $safeName = $d -replace '[^A-Za-z0-9_.-]', '_'
    $outJsonl = Join-Path $dumpDir "failure_logs_$safeName.jsonl"
    $raw = & $adb -s $d shell "run-as com.example.gemgemgen cat files/automation_failure_logs.jsonl 2>/dev/null"
    if ($LASTEXITCODE -eq 0 -and $raw) {
        $raw | Set-Content -Path $outJsonl -Encoding UTF8
        Write-Host "[OK] failure_logs -> $outJsonl"
    } else {
        Write-Host "[INFO] $d : 실패 진단 로그 없음 (0건 또는 로거 미포함 구버전 앱)"
    }

    # 2) 시스템 logcat 보조 수집 (앱 실패 태그 + OS 킬/크래시 이벤트)
    $outLogcat = Join-Path $dumpDir "logcat_app_$safeName.txt"
    & $adb -s $d logcat -d -v threadtime -s GemGemGenFailureLog:V FloatingBarController:V AndroidRuntime:E |
        Set-Content -Path $outLogcat -Encoding UTF8

    $outEvents = Join-Path $dumpDir "logcat_events_$safeName.txt"
    & $adb -s $d logcat -d -b events -v threadtime |
        Select-String -Pattern "am_kill|am_crash|am_proc_died|am_anr" |
        Select-String -Pattern "googlequicksearchbox|bard|gemgemgen" |
        Set-Content -Path $outEvents -Encoding UTF8

    $outBinder = Join-Path $dumpDir "logcat_binder_$safeName.txt"
    & $adb -s $d logcat -d -v threadtime |
        Select-String -Pattern "Too many Binders|TransactionTooLargeException|OutOfMemoryError" |
        Select-Object -Last 50 |
        Set-Content -Path $outBinder -Encoding UTF8
}
```

#### 실패 진단 로그(`failure_logs_*.jsonl`) 원스톱 파서

JSONL 스키마 필드: `timestampIso`, `category`, `step`, `message`, `deviceModel`, `androidRelease`, `appVersions` (`bard`, `gsa`, `gemgemgen`), `activePackage`, `windows[]` (`pkg`, `nodeCount`, `nodes[]`: `cls`, `id`, `text`, `desc`, `flags`, `bounds`).

> [!NOTE]
> 프롬프트 원문은 `<editable len=N>`, `<equals_hint>`, `<empty>`로, 이메일은 `jo***@gmail.com` 형태로 자동 마스킹되어 저장됩니다.

```powershell
Get-ChildItem -Path $dumpDir -Filter "failure_logs_*.jsonl" | ForEach-Object {
    Write-Host "`n==================== $($_.Name) ====================" -ForegroundColor Yellow
    $entries = Get-Content $_.FullName -Encoding UTF8 |
        Where-Object { $_.Trim() -ne '' } |
        ForEach-Object {
            try { $_ | ConvertFrom-Json } catch { $null }
        } | Where-Object { $_ -ne $null }

    Write-Host "총 실패 건수: $($entries.Count)"
    if ($entries.Count -eq 0) { return }

    Write-Host "`n[1] 카테고리 / 단계 / 메시지 빈도 집계" -ForegroundColor Cyan
    $entries | Group-Object category, step, message | Sort-Object Count -Descending |
        Select-Object Count, Name | Format-Table -AutoSize

    Write-Host "[2] 실패 당시 activePackage 분포" -ForegroundColor Cyan
    $entries | Group-Object activePackage | Sort-Object Count -Descending |
        Select-Object Count, Name | Format-Table -AutoSize

    Write-Host "[3] 최근 실패 5건 상세 (버전 비교 + 핵심 노드 스냅샷)" -ForegroundColor Cyan
    $entries | Select-Object -Last 5 | ForEach-Object {
        $ver = if ($_.appVersions) {
            ($_.appVersions.PSObject.Properties | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join ', '
        } else { '-' }
        Write-Host "--- $($_.timestampIso) | $($_.category) | step=$($_.step) | pkg=$($_.activePackage) | [$ver]" -ForegroundColor Magenta
        Write-Host "    msg=$($_.message)"
        foreach ($w in @($_.windows)) {
            Write-Host "    [window pkg=$($w.pkg) traversed=$($w.nodeCount) captured=$(@($w.nodes).Count)]"
            foreach ($n in @($w.nodes)) {
                Write-Host "      $($n.cls) | id='$($n.id)' | text='$($n.text)' | desc='$($n.desc)' | [$($n.flags)] | $($n.bounds)"
            }
        }
    }
}
```

#### 실패 원인 3분류 판정표 (패치 방향 결정용)

| 분류 | 판별 신호 | 대응 원칙 |
| :--- | :--- | :--- |
| **A. UI 노드/식별자 변경형** | `activePackage`가 Gemini/Google/Settings이고, `windows[].nodes`에 신규 `resource-id`, 바뀐 `text`/`desc`, 계층 구조 변화 또는 미매칭 버튼 노출 | **노드 개선 후보 목록 작성** → 3단계에서 해당 시나리오를 우선 집중 실측하여 다중 Fallback 반영 |
| **B. 타이밍/상태/복구 결함형** | 입력창 `<equals_hint>` 또는 `<editable len=N>` 잔류, 사이드바 미닫힘, 음수 `bounds`(화면 밖 노드), 팝업/배너 가림 | 대기(`settle`/폴링), 상태 판별, 예외 복구, 배경/팝업 제외 가드 점검 |
| **C. OS 킬/환경 요인형** | `activePackage`가 런처/GemGemGen 등으로 이탈 + `logcat_events`의 `am_kill`/`am_proc_died`/`am_crash` 또는 `Too many Binders` 확인, 접근성 서비스 중단 | **노드 오패치 금지** — 환경/메모리 정리 임계치/OS 제약 문제로 분리 보고 |

- 실패 로그가 **0건**이거나 구버전 앱이라 파일이 없으면 경고로 멈추지 않고 **바로 3단계 Live S0~S6 전수조사**로 진입합니다.
- 실패 당시 `appVersions`(`bard`, `gsa`)와 현재 기기 버전이 다르면 *"업데이트 이전 로그 포함"*으로 구분해서 해석합니다.

---

### 3단계: Gemini 전 시나리오 자동 순회 & XML 덤프 (S1 ~ S6)

> [!TIP]
> 2단계 실패 로그에서 특정된 실패 시나리오(예: `Subsequent` 상단 툴바, `ACCOUNT_SWITCH`, `COT_EXTRACT`, `MEMORY_CLEANUP`, 특정 배너/팝업)가 있다면 **반드시 해당 상태 재현·실측을 최우선으로 포함**합니다.

공통 덤프 헬퍼 함수를 세션에 선언해 실패 시 재시도(애니메이션 대기)하도록 합니다:

```powershell
function Dump-UiState {
    param([string]$Name)
    $remote = "/data/local/tmp/ggg_$Name.xml"
    $local = Join-Path $dumpDir "$Name.xml"
    for ($i = 1; $i -le 3; $i++) {
        & $adb -s $dev shell uiautomator dump $remote | Out-Null
        if ($LASTEXITCODE -eq 0) {
            & $adb -s $dev pull $remote $local | Out-Null
            if ((Test-Path $local) -and ((Get-Item $local).Length -gt 200)) {
                Write-Host "[OK] $Name -> $local"
                return $local
            }
        }
        Start-Sleep -Milliseconds 800
    }
    Write-Warning "[FAIL] $Name dump failed"
    return $null
}
```

아래 **시나리오 매트릭스 전체**를 순서대로 실측합니다. (화면이 이미 특정 상태에 있다면 현재 상태도 먼저 `s0_initial.xml`로 찍어 실제 사용자가 겪는 출발 상태를 보존합니다!)

| ID | 화면 상태 | 진입/조작 방법 | 핵심 확인 대상 (누락 없이 전수 점검) |
| :--- | :--- | :--- | :--- |
| **S0** | **현재 출발 상태** *(선택/권장)* | 앱 전환 직후 손대지 않고 바로 덤프 | 실사용 중 막혔던 바로 그 화면의 원형 보존 |
| **S1** | **새 채팅방 (Idle / Zero State, 사이드바 닫힘)** | Gemini 실행 → 필요 시 `새 채팅` 진입(또는 `am start`) 후 대기 | 툴바 ID·`임시 채팅`·`업그레이드` 등 우측 형제 버튼·프로필 아바타 유무·`사이드바 열기` 라벨·접힌/펼친 입력창 ID/힌트·마이크/Live 버튼(오클릭 제외 대상) |
| **S2** | **사이드바 열림 상태 (Drawer Open)** | **기존 대화방**에서 좌상단 `사이드바 열기` 탭 후 0.8초 대기 | 드로어 컨테이너 ID·하단 `'채팅'` FAB(신규 Hydrogen/변형 UI, `chat_mode_toggle`·`thread_item` 구분)·구형 `'채팅 검색'`/`'새 채팅'`·배경 툴바 숨겨진 `'새 채팅'` 겹침 여부·하단 프로필 행 중첩 `'설정'` 버튼·`사이드바 닫기` 라벨·스크롤 영역(`scrollable=true`) |
| **S3** | **텍스트 입력 중 / 키보드 노출 (Typing / Ready to Send)** | 새 채팅 입력창 탭 → `"ping"` 입력 → 0.6초 대기 | 입력창 `EditText`/ID/`text` vs `hint`·Compose 전송 컨테이너(`assistant_robin_input_send_button_compose`) 내부 클릭 가능 자식 노드·전송 버튼 `desc`/`text`·제외 대상(마이크·음성·녹음·중지·mic·voice·live·stop)·IME 노출 시 노드 가시성 |
| **S4-A** | **전송 직후 / 응답 생성 중 (Generating)** | 전송 버튼 탭 → 0.8~1.2초 대기 *(타이밍 포착)* | 입력창 초기화 여부(`isSendConfirmed` 근거)·중지 버튼(`assistant_robin_stop_icon_button_compose`, `desc='대답 생성 중지'`) 구조(전송 오탐 방지)·`assistant_robin_response_streaming_status_a11y` 상태 문구·상단 툴바 변화 |
| **S4-B** | **기존 대화방 / 응답 완료 (Active Thread / Post-Send)** | 응답 완료 대기(3~5초) 후 덤프 | **새 채팅방(S1)과 다른 UI 차이점 전수 기록!** 상단 툴바 `'새 채팅'`(반복 실행 `Subsequent` 진입점)·`'옵션 더보기'`(프로필 버튼 없음 가드)·한도 배너(`assistant_robin_input_plate_quota_banner`) 노출 시 입력창 ID 불변 여부·재입력/재전송 버튼 상태 |
| **S5-A** | **계정 메뉴 열림 (Bento Collapsed)** | S1(Zero State) 프로필 아바타 탭 후 0.8초 대기 | Bento 컨테이너 ID·닫기 버튼 ID/라벨·헤더 컨테이너·`og_compact_header_text_container`(로그인/접힘 `content-desc` 위치)·chevron·primary/secondary 텍스트 ID |
| **S5-B** | **계정 목록 펼침 (Bento Expanded)** | 계정 헤더/chevron 탭 후 0.8초 대기 → **측정 후 닫기(계정 변경 X)** | `accounts`/스크롤 컨테이너 ID·각 계정 row ID·primary/secondary 정보 ID·`og_compact_header_text_container` 내 `계정 목록을 펼쳤습니다/접습니다` 등 상태 라벨 |
| **S6** | **예외·보조 상태 (해당 시 / 가능 시)** | ① 태블릿(또는 분할 창) UI 변형·사이드바 상시 열림 ② 공지/업그레이드/안전경고 팝업 ③ (요청·변경 시) 강제 중지 설정/최근 앱 | 상시 사이드바 판별 신호·분할 창 좌표 계산 정확도·팝업 닫기 버튼·`ForceStop`/`task_close` 리소스 ID |

> [!TIP]
> **`uiautomator dump` 안정 수집 팁**:
> - Compose/동영상/스트리밍 애니메이션 중이면 idle 대기가 실패할 수 있습니다. 1~2초 대기 후 재시도하거나, `--compressed` 옵션을 보조로 시도하고, 그래도 안 되는 시나리오는 억지로 추측하지 말고 최종 보고표에 **`실측 불가(사유)`**로 명시합니다.
> - **두 프로세스가 동시에 `uiautomator dump`를 호출하면** `IllegalStateException: UiAutomationService already registered`가 발생하므로 반드시 순차 실행합니다.
> - **입력창에 한글이 필요한 경우** `adb shell input text`는 한글을 깨뜨리므로, 전송 테스트는 영문(`"ping"`)으로 진행하고 라벨은 XML에서 직접 확인합니다.

---

### 4단계: 전체 덤프 일괄 파싱 & 코드베이스 전수 대조

수집한 **모든 XML 파일**을 한 번에 파싱해 핵심 속성을 표/텍스트로 추출합니다:

```powershell
Get-ChildItem -Path $dumpDir -Filter "*.xml" | Sort-Object Name | ForEach-Object {
    Write-Host "`n==================== $($_.Name) ====================" -ForegroundColor Cyan
    [xml]$xml = Get-Content $_.FullName -Encoding UTF8
    $xml.SelectNodes("//node[@resource-id != '' or @text != '' or @content-desc != '' or @clickable = 'true' or @scrollable = 'true']") |
        ForEach-Object {
            $id = $_.GetAttribute('resource-id')
            $cls = $_.GetAttribute('class') -replace '^.*\.', ''
            $txt = $_.GetAttribute('text')
            $desc = $_.GetAttribute('content-desc')
            $flags = @()
            if ($_.GetAttribute('clickable') -eq 'true') { $flags += 'CLK' }
            if ($_.GetAttribute('checkable') -eq 'true') { $flags += 'CHK' }
            if ($_.GetAttribute('enabled') -eq 'false') { $flags += 'DIS' }
            if ($_.GetAttribute('scrollable') -eq 'true') { $flags += 'SCR' }
            if ($_.GetAttribute('focused') -eq 'true') { $flags += 'FOC' }
            if ($_.GetAttribute('editable') -eq 'true') { $flags += 'EDT' }
            $flagStr = ($flags -join ',')
            if ($id -ne '' -or $txt -ne '' -or $desc -ne '' -or $flagStr -match 'SCR') {
                "$cls | id='$id' | text='$txt' | desc='$desc' | [$flagStr] | $($_.GetAttribute('bounds'))"
            }
        }
}
```

#### 시나리오별 필수 대조 체크리스트

- [ ] **실패 로그 스냅샷 vs Live 덤프 교차 대조** *(2단계 로그 수집 시 필수)*
  - 2단계 `failure_logs_*.jsonl`에서 발견된 실패 건의 `windows[].nodes`(예: 한도 배너, 안전경고, A/B 사이드바 변형, CoT 시트, Bento 예외 상태)가 3단계 Live 덤프에 나타나지 않았더라도 누락 없이 코드베이스와 대조했는가?
  - 실패 당시 `activePackage`·`step`·`appVersions` 기준으로 **A(노드 변경) / B(타이밍·상태) / C(OS 킬·환경)** 3분류가 완료되었는가?
  - C(OS 킬·환경)로 판정된 실패를 잘못된 노드 Fallback 추가로 우회하지 않았는가?
- [ ] **S1 (새 채팅 Idle)**
  - `TOOLBAR_COMPOSE` / `TOOLBAR_HEADER_CONTAINER` 외 신규 툴바 컨테이너 ID가 생겼는가?
  - `임시 채팅`, `업그레이드` 등 우측 버튼 배치로 **Zero State 프로필 아바타 좌표 계산**이 어긋나지 않는가?
  - `사이드바 열기` 후보군(`openSidebarCandidates`)과 일치하는가?
  - 접힌/펼친 입력창 ID(`CHAT_INPUT_TEXT`, `COLLAPSED_INPUT_HALF_SHEET`) 및 `INPUT_KEYWORDS`가 맞는가?
- [ ] **S2 (사이드바 열림)**
  - `SIDEBAR_DRAWER_CONTAINER` 또는 `closeSidebarCandidates`로 `isSidebarOpen()`이 정확히 `true`인가?
  - 하단 `'채팅'` FAB의 라벨/클릭 가능 계층이 바뀌지 않았는가? (`chat_mode_toggle`, `thread_item` 오탐 차단 유지)
  - **`findSidebarChatFabNode()`에서 `findNodesByText(drawerNode, ...)` 선확인을 쓰지 않았는가?** (Compose 드로어 가상 노드 누락 → 즉시 실패 유발)
  - 구형 `findNewChatNearestToSearch()`가 **`SIDEBAR_DRAWER_CONTAINER` 내부로 탐색 범위를 제한**하고 있는가? (미제한 시 `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`로 노출된 배경 툴바 `'새 채팅'`이 `'채팅 검색'` 바로 뒤에서 오선택되어 사이드바가 안 닫힌 채 생성됨)
  - 구형 사이드바 하단 프로필 행에 `'설정'` 버튼이 중첩되어 있어도, `PLUS`/`PRO` 등 명시적 배지·키워드가 있는 행은 제외되지 않고 내부 `'설정'` 버튼만 제외되는가?
  - 스크롤 복원(`ACTION_SCROLL_BACKWARD`) 대상 `scrollable=true` 노드가 좌측 영역 판별 기준을 통과하는가?
- [ ] **S3 (입력 중 / 키보드 노출)**
  - 텍스트 입력 후에도 입력창 `resource-id`가 바뀌지 않는가? `hint`와 `text` 구분이 유효한가?
  - `DEFAULT_INPUT_VIEW_IDS`에서 실측 1순위(`COLLAPSED_INPUT_HALF_SHEET`)가 먼저 조회되는가?
  - `INPUT_SEND_BUTTON_COMPOSE` 내부 클릭 가능 자식 노드 및 제외 키워드(`마이크`, `음성`, `녹음`, `중지`, `mic`, `microphone`, `voice`, `live`, `stop`)가 정상 동작하는가?
  - 신규 전송 `desc`/`text` 후보가 있다면 `SEND_KEYWORDS` 및 `SEND_VIEW_IDS`에 반영했는가?
- [ ] **S4-A / S4-B (전송 직후 / 기존 대화방)**
  - **S1과 달라진 툴바 구성**을 확인: `새 채팅` 버튼 위치/라벨이 `TOOLBAR_NEW_CHAT_CANDIDATES`와 맞는가?
  - 기존 대화방 상단에 `옵션 더보기`가 있을 때 프로필 오클릭 방지 가드가 작동하는가?
  - 응답 생성 중(`STOP_ICON_BUTTON_COMPOSE` / `대답 생성 중지` / `Stop`) 버튼이 `findSendNode()`에 잘못 잡히지 않는가?
  - 전송 후 입력창이 비워지거나 텍스트가 사라져 `isSendConfirmed()`가 확실히 `true`를 반환하는가?
- [ ] **S5-A / S5-B (Bento 계정 메뉴)**
  - 프로필 진입 버튼 ID/설명(`profileButtonViewIds`, `profileButtonDescriptions`) 변경 여부
  - Bento 컨테이너, 닫기 버튼, 헤더, **`og_compact_header_text_container`**, chevron, `accounts`, 스크롤, 계정 행 ID·라벨 변경 여부
  - `findExplicitProfileButtonNode()`에서 `compactHeaderTextContainerIds`가 제외되어 오탐이 없는가?
  - 펼침 판별 문자열(`계정 목록을 펼쳤습니다` 등) 변경 여부
- [ ] **S6 (예외·태블릿·보조)**
  - 태블릿 분할 창 및 사이드바 변형(`'에이전트'` 없음 + 하단 `'채팅'` FAB 등)에서도 동일하게 매칭되는가?
  - 태블릿 사이드바 상시 열림 시 `isSidebarOpenModeEnabled` 경로(열기 스킵 → 바로 사이드바 `'채팅'` FAB / `'새 채팅'`) 정상 매칭 여부
  - 팝업/배너/오류 화면 닫기 또는 탈출 경로 확인

#### 시행착오 기반 필수 방어 규칙 (절대 어기지 말 것)

1. **Compose 드로어 서브트리에 `findAccessibilityNodeInfosByText(drawerNode, ...)` 선확인 금지**
   - 정적 XML에서는 `TextView text='채팅'`이 보이더라도, Android `findAccessibilityNodeInfosByText()`를 `ComposeView` 컨테이너(`drawerNode`)에 호출하면 가상 노드가 누락되어 즉시 `null`을 반환합니다. 하단 FAB 등 Compose 노드는 **역방향 지연 순회(`reverse = true`)**로 직접 탐색합니다.
2. **드로어 내부 탐색은 반드시 컨테이너 범위 제한 + 배경 툴바 제외**
   - `GeminiAccessibilityService`는 `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`로 동작하므로, 사이드바가 열려 있어도 배경 툴바 노드가 트리에 남아 좌표가 겹칩니다. `'새 채팅'` 탐색 시 `assistant_robin_side_nav_host_drawer_container` 내부로 한정하고, 폴백 시 `DEFAULT_TOOLBAR_IDS` 자손을 제외합니다.
3. **고정 대기(`INPUT_CONFIRM_WAIT_MS` 등)는 무작정 0ms로 생략하지 않기**
   - 속도 개선 시에도 텍스트 반영 확인 대기(`INPUT_CONFIRM_WAIT_MS`)는 최소 안전선(예: `200ms`)을 유지해 긴 프롬프트(6,000자+) 누락을 방지합니다.
4. **정적 XML 대조만으로 끝내지 말고 실기기 `screenrecord`로 검증**
   - 특히 속도 개선·노드 탐색 변경 후에는 반드시 **기존 대화방 + 사이드바 열림 출발 상태**에서 3회 반복 실행을 녹화해 사이드바 닫힘과 전 회차 성공을 육안 확인합니다.
5. **범용 리소스 ID 단독 매칭 금지 & 상위 컨테이너 컨텍스트 분리 (One UI 설정·팝업 오클릭 방어)**
   - `com.android.settings:id/button1` 같은 범용 ID는 삼성 One UI 6.1(태블릿/DeX) 앱 정보 하단 바(`bottom_bar`)에서 `'열기'` 버튼으로 쓰입니다. 이를 확인 팝업 ID로 두거나 라벨 확인 없이 ID 단독 폴백을 허용하면 Google 앱이 잘못 실행됩니다.
   - 동일 패키지(`com.android.settings` 등)에 배경 화면과 팝업이 함께 노출될 때는 상위 컨테이너(`bottom_bar`/`button_bar` 제외, `buttonPanel`/`parentPanel` 확인)로 분리하고, 이전 단계 버튼(`button3` `'강제 중지'`)이 다음 단계(팝업 대기)에서 재선택되지 않도록 순수 매처(`*Matcher`) 단위 테스트로 고정합니다.
   - 스마트폰과 태블릿(DeX)의 Android/One UI 버전이 다를 수 있으므로, S6 점검 시 두 기기의 설정·시스템 UI 차이를 함께 확인합니다.

---

### 5단계: 최소·안전 패치 & 회귀 테스트 보강

1. **파일 역할별 반영**
   - 새/변경 View ID → `GeminiNodeDescriptors.kt`에 상수 추가 및 리스트에 **신규 1순위 / 구형 2순위** 순서로 반영
   - 새 텍스트/라벨/제외 키워드 → `GeminiAccessibilityNodeFinder.kt` 또는 `GeminiAccountSwitchPlanner.kt`의 후보군 리스트에 추가(`.trim()`, 대소문자 무시)
   - 상태 판별/오클릭 방지 구조 변경 → `GeminiAccessibilityNodeFinder.kt`, `GeminiPromptAutomation.kt`, `GeminiAccountSwitchNodeFinder.kt`
2. **하위 폴백 보존 규칙**
   - 이번에 실측되지 않은 구형 ID/라벨이라도 **충돌(오클릭) 위험이 없으면 유지**합니다. (A/B 롤아웃·기기별 지연 업데이트 대응)
   - 단, 오클릭을 유발하는 ID/라벨/조건은 반드시 제거하거나 제외 가드를 추가합니다.
3. **테스트 동시 갱신**
   - 이번에 실제로 달라졌던 UI 시나리오(예: S4 기존 대화방 툴바, S3 Compose 전송 버튼, S2 FAB, S5 Bento)와 **2단계 실패 로그에서 포착된 실제 실패 케이스(A/B 분류)**를 **단위 테스트 케이스로 반드시 추가**하여 재발을 막습니다.
4. **관련 문서 동기화 (변경점이 있을 때만)**
   - 해당 사양 문서가 있으면 확인된 앱 버전과 식별자 변경 내역을 갱신합니다.
5. **변경점이 없는 경우**
   - 전수조사 결과 모든 시나리오가 기존 코드와 완벽히 일치한다면, 불필요한 코드 수정 없이 *"변경 불필요 (전 시나리오 정상 매칭)"*으로 정직하게 보고합니다.

---

### 6단계: 국소 검증, 임시 파일 정리, 결과 보고

1. **국소 단위 테스트 1회 순차 실행** (`AGENTS.md` 원칙 — 전체 테스트 남발 금지, 병렬 실행 금지)
   ```powershell
   .\gradlew testDebugUnitTest `
     --tests "com.example.gemgemgen.GeminiAccessibilityNodeFinderTest" `
     --tests "com.example.gemgemgen.GeminiNodeDescriptorsTest" `
     --tests "com.example.gemgemgen.GeminiAccountSwitchAutomationTest" `
     --tests "com.example.gemgemgen.AccessibilityPromptAutomationFailurePropagationTest" `
     --tests "com.example.gemgemgen.AutomationFailureDiagnosticLogTest"
   ```
   *(강제 중지/최근 앱 코드를 수정한 경우 `--tests "com.example.gemgemgen.GoogleAppForceStopAutomationTest"` 추가)*

2. **기기 설치 및 실기기 3회 반복 검증 (패치·속도 개선 시 필수)**
   - 원격/다중 기기 배포는 `remote-install` 스킬 절차를 우선 사용하거나, `.\gradlew :app:assembleDebug` 후 `adb -s <DEV> install -r -d`로 설치합니다.
   - **사용자 설정 안전 백업/복원 절차**:
     1. 테스트 전 `run-as com.example.gemgemgen`으로 `files/datastore/{automation_settings,last_run_snapshot,prompt_history,remote_automation}.preferences_pb`를 `cache/ggg_bak/`에 백업합니다.
     2. **기존 대화방 + 사이드바 열림 출발 상태**에서 `"ping"` 3회 반복 자동화를 `screenrecord`로 녹화해 사이드바 닫힘·전 회차 전송 성공을 확인합니다. *(구형/신규 UI 계정이 모두 있으면 각각 검증)*
     3. 완료 후 `am force-stop com.example.gemgemgen` → 백업 파일 원복 및 `cache/ggg_bak` 삭제 → **접근성 서비스 재활성화**(기존 타사 서비스 `DeckBluetoothAccessibilityService` 등을 덮어쓰지 않고 보존!) → 원래 동작 모드(`일반`/`송신`/`수신`)·프롬프트 길이·반복 횟수 복원을 확인합니다.
   - **선행 테스트 컴파일 오류로 `testDebugUnitTest`가 막힐 때**: 작업 외 파일은 임의로 수정하지 말고, `:app:compileDebugKotlin` / `:app:assembleDebug` 성공 + 실기기 녹화 3회 검증 결과를 보고하고 차단된 파일·라인을 명시합니다.

3. **임시 덤프·녹화 파일 완전 정리** (기기 + PC 모두 삭제)
   ```powershell
   & $adb -s $dev shell "rm -f /data/local/tmp/ggg_*.xml /data/local/tmp/ggg_*.mp4"
   Remove-Item -Path $dumpDir -Recurse -Force -ErrorAction SilentlyContinue
   ```

4. **최종 보고 필수 항목**
   - **환경 정보**: 실측 기기(모델명), `com.google.android.apps.bard` 및 `com.google.android.googlequicksearchbox` 버전
   - **실패 로그 분석 요약표**: 수집 건수(기기별), 실패 당시 버전 일치 여부, 카테고리/단계/원인 3분류(`A. 노드 변경` / `B. 타이밍·상태` / `C. OS 킬·환경`), 노드 개선 반영 내역 *(로그 0건 또는 미포함 구버전 시 사유 명시)*
   - **시나리오 매트릭스 결과표 (S0~S6)**: 상태(`실측 완료` / `변경 발견` / `패치 완료` / `이상 없음` / `실측 불가(사유)`)
   - **식별자 전후 대조표**: 시나리오 / 항목 / 기존 값 / 실측 신값 / 적용된 Fallback 우선순위 및 오클릭 가드
   - **파일 증감표** (`AGENTS.md` 형식: 프로덕션·테스트 분리, 파일 링크, +/-/순증감, 요약)
   - **사용자 직접 확인 체크리스트** (실제 송신/수신 환경에서 1~2분 안에 확인할 항목)
   - *(선택 안내)* 패치 검증 후 과거 실패 로그를 비우고 싶을 때 복사할 명령어 (에이전트가 임의 삭제하지 않고 사용자 선택으로만 안내):
     ```powershell
     & $adb -s $dev shell "run-as com.example.gemgemgen rm -f files/automation_failure_logs.jsonl"
     ```

---

## [부록 A] 보조 대상 앱 (명시 요청 시에만)

사용자가 ChatGPT 또는 Flow 점검을 명시적으로 요청한 경우에만 아래 대응 파일로 동일한 S1~S4(메인/메뉴·새 채팅/입력/전송 직후) 절차를 수행합니다.

| 대상 앱 | 패키지명 | 관련 파일 / 테스트 |
| :--- | :--- | :--- |
| **ChatGPT** | `com.openai.chatgpt` | `ChatGptAccessibilityNodeFinder.kt`, `ChatGptAccessibilityNodeFinderTest.kt`, `docs/chatgptaddmvp.md` |
| **Flow** | `AppDefaults.FLOW_PACKAGE_NAME` | `FlowAccessibilityNodeFinder.kt`, `FlowAccessibilityNodeFinderTest.kt` |
