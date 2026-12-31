# 인수인계: 작업 내용과 남은 일

2026-12-28 기준, `main` `dc9550c`의 상태입니다. 새 대화나 다른 도구에서 이어서 작업할 때 이 문서를 먼저 읽게 하세요.

> 이렇게 시작하면 됩니다: "jangsangin/Seraphim_on2xtbox 저장소의 HANDOFF.md를 읽고 이어서 해줘. 이번에 할 일은 ○○야."

저장소에 접근할 수 없는 대화라면 이 문서와 고칠 파일, LSPosed 로그를 함께 올리면 됩니다.

## 1. 지금 상태

- 이 저장소의 작업은 모두 `main`에 병합됐고, 열린 PR은 없습니다.
- 마지막 테스트 APK는 [17.0.3.830](https://github.com/jangsangin/Seraphim_on2xtbox/actions/runs/52071740496)입니다. `main`과 소스가 같고, 2027-03-27까지 내려받을 수 있습니다.
- 원본 `MiToverG422/ONextBox`의 최신 커밋(`ee2d691`, 12-16)까지 반영돼 있습니다.
- 원본은 12-31에 새로 쓴 앱 [OruviaX](https://github.com/MiToverG422/OruviaX)로 옮겨 갔습니다. git으로 병합할 수 없고 시스템 UI 기능이 없어, 필요한 수정만 직접 옮깁니다(`fda9e95`까지 확인, `third_party/oruviax`).

| 저장소 | 역할 | 상태 |
|---|---|---|
| [Seraphim_on2xtbox](https://github.com/jangsangin/Seraphim_on2xtbox) (옛 이름 ONextBox) | 주 저장소. ColorOS 17용 루트/LSPosed 도구 | 진행 중 |
| [immo.yamada](https://github.com/jangsangin/immo.yamada) | 야마다 모듈. 제어 센터 코드의 원조 | 진행 중. 1.0.180 기반, PR 34까지 병합 |
| [seraphim-addon](https://github.com/jangsangin/seraphim-addon) | `main`은 LeSeraphim 런처 모듈. 자체 `HANDOFF.md` 있음 | SeraphimBox(PR 1, 2)는 열려 있고 보류 중 |
| [pui-themed-coloros](https://github.com/jangsangin/pui-themed-coloros) | ColorOS 테마 오버레이 | 내 기기 아이콘 수정까지 병합 |
| [AndroidLiquidGlass](https://github.com/jangsangin/AndroidLiquidGlass) | 유리 효과 라이브러리 | PR 100으로 이식했다가 12-30에 Op15-c2s 유리로 교체함 |

**기기:** OnePlus 15 중국판(PLK110), ColorOS 17.0.2, 화면 1272×2772, 시스템 런처 17.6.5(170060005)

## 2. 남은 일

폰 확인을 기다리던 항목(PR 135, 136, 144, 145, 146, immo PR 34)은 2026-12-28에 모두 해결된 것으로 확인받았습니다. 아래는 그 밖에 남은 것입니다.

### 알려진 한계와 다시 볼 것

- 가로 홈에서 세로 전용 앱을 쓸어 올린 채 멈춰 **최근 앱으로 갈 때** 창이 튈 수 있습니다. 뒤로 가기로 닫는 동작은 "그나마 괜찮다"고 해서 일부러 건드리지 않았습니다.
- 12-17~18 점검(빌드 17.0.3.692)에서 대상을 찾지 못해 경고를 남긴 훅이 있습니다. 전화의 카운트다운과 위험 앱 클라우드, 앱 마켓의 시작 화면·카드·상세, 갤러리 AI 보정과 잠금 해제, 유체 구름 카드의 내용 배경, 구글 Lens AI입니다. 그 뒤 버전에서는 다시 점검하지 않았습니다.
- 다른 런처 기능(`LauncherIos*`, `LauncherGestureHooker`, `LauncherHomePredictionHooker`, `LauncherGridTargets`)에는 난독화된 짧은 이름을 쓰는 곳이 있습니다. 17.6.5에서 모두 확인하지는 않았습니다.
- 글라스(ColorGlass, 12-30)는 폰에서 아직 확인하지 않았습니다. 켜 둔 상태에서 APK를 새로 설치하면 SystemUI와 런처는 다시 시작할 때까지 이전 코드로 계속 동작합니다. 측면 볼륨 퍼센트, 제어 센터 슬라이더 퍼센트, 유체 구름 재질처럼 같은 화면을 고치는 기존 기능과 함께 켜면 겹쳐 보일 수 있습니다.
- 글라스에 들어 있는 모치 엔진(`MochiGlass*.kt`)의 원 출처에는 공개 라이선스가 없습니다. 리노가 알고 공개 저장소에 넣기로 했고, 시험한 뒤 저장소를 비공개로 바꿀 계획입니다. 자세한 내용은 `third_party/colorglass/NOTICE`에 있습니다.
- 레일의 미디어 카드에는 유리 효과가 보이지 않습니다. 시도해 본 뒤 순정 그대로 두기로 했습니다(PR 101 닫음).

### 정하지 않은 것

- **SeraphimBox:** ONextBox 기능을 별도 앱으로 옮기는 작업입니다. PR 2(YukiHookAPI 방식)가 PR 1을 대체하지만 폰에서 확인하지 않았습니다. 계속할지, 두 PR을 닫을지 정해야 합니다.
- **점검 스크립트:** [`onextbox-device-check.sh`](https://github.com/jangsangin/Seraphim_on2xtbox/blob/claude/project-thread-icja6t/scripts/onextbox-device-check.sh)는 `claude/project-thread-icja6t` 브랜치에만 있습니다. 이 브랜치를 지우면 함께 사라집니다.

## 3. 지금까지 한 일

### 제어 센터 (`app/src/main/java/com/mi/onextbox/lsp/controlcentre`)

iOS 제어 센터를 본뜬 구성입니다. 레일, 폴더, 자유 배치는 의도한 것이니 순정처럼 되돌리지 마세요.

- 오른쪽 페이지 레일: 메인, 미디어, 추가 패널. 미디어 패널은 SystemUI의 순정 확장 카드를 가져다 씁니다. 그린 카드(`RailExpandedPlayer`)는 실패했을 때만 나옵니다.
- 폴더: 타일별 크기 조절, 이름 두 줄 표시, 순정과 같은 편집 동작, 가로에서 8열 펼침
- 내 기기 카드: 2×1은 순정 글자 카드, 4×1은 아이콘 카드. 깜빡임과 패널 쌓임 해결, 폰에서 확인됨 (PR 121~127)
- 가로 모드 한 줄 8개(PR 133), 잠금화면 타일 동작(PR 42), 제어 센터 테마(PR 117, 119), 모서리 설정 연동(PR 113)
- 순정 타일 크기 스위치(PR 144): 기본 꺼짐. 켜면 한 페이지가 8줄에서 7줄이 됩니다. 원형 타일 크기는 스크린샷으로 순정과 같은 것을 확인했습니다.

### 런처 (`lsp/Launcher*.kt`)

- 홈 화면 회전과 가로 배치(PR 137~140), 가로 앱 보관함과 카테고리(PR 141)
- 회전할 때 시계 위젯의 깜빡임과 흰색 문제(PR 140~143). 폰에서 확인됨
- 가로 앱 열기·닫기 애니메이션(PR 141, 146), APK 설치 뒤 기능이 꺼지던 문제(PR 145)
- 구글 검색창 복구와 17.6.5 대응(PR 135, 136), 자유 폴더, 모든 앱 숫자 배지

### 그 밖

- 설정 앱 애드온(PR 104, 105, 112, 115, 116): 설정 홈에서 ONextBox 기능을 바로 엽니다. 코드는 `lsp/SettingsAddon*.kt`입니다.
- 원본 전체 병합(PR 106)과 그때 빠진 포크 수정 복원(PR 111)
- 시스템 속성 미러링 제거(PR 97), 전체 최적화(PR 99), 재시작 반복 보호(PR 102)
- 글라스 (실험적) 페이지를 Op15-c2s의 "기능" 탭으로 교체(12-30). 엔진은 `app/src/main/java/dev/glass/soundbar`, 옵션 목록은 `lsp/ColorGlassPages.kt` 하나이고 앱 화면과 설정 앱 애드온이 함께 씁니다. 옵션을 더할 때는 이 파일만 고치면 됩니다. PR 100의 유리 스타일은 이때 지웠습니다.
- 글라스에서 원본(Op15-c2s)과 일부러 다르게 둔 모양(12-30, 리노 요청): 볼륨 패널과 그 아래 버튼은 라이트 모드에서도 투명하고, 흰색 면(켜진 타일, 슬라이더 채움)은 리노가 기준으로 정한 Op15-c2s 커밋 3302334 그대로입니다. 그 뒤의 굴곡(a527e6d), 회색기 빼기(d4773c3), 광택(67c9936) 커밋은 넣지 않습니다. 리노가 보낸 원본 사진의 흰색을 재서 확인했습니다. 여기에 가장자리의 얇은 광택 선만 더했습니다(리노가 미리보기를 보고 선택). 원본을 다시 가져올 때 되돌리지 않습니다. 목록은 `third_party/colorglass/UPSTREAM.txt`.
- 글라스에 제어 센터 빛 효과 세 가지를 Op15-c2s의 `light-spread` 브랜치에서 옮겼습니다(12-31). 누르면 주변까지 번지는 빛, 슬라이더 빛과 입자(`GlassLightField.kt`, `GlassSparkles.kt`), 비행기 모드 아이콘 날아가기(`GlassPlaneFlight.kt`)이고 모두 기본은 꺼짐입니다. 입자는 슬라이더 양 끝에서 나와 채움 끝으로 흐릅니다(리노 확인). LSPosed 로그에 "Light spread", "Slider surfaces", "Plane flight"로 남깁니다. 비행기는 아이콘 뷰만 움직이고 타일 표면은 건드리지 않습니다. 가로 슬라이더는 틀 안의 레이아웃 속에 순정 슬라이더가 있어 값을 안쪽까지 찾아 읽습니다(12-31). 안 보이는 페이지의 슬라이더도 뒤에서 다시 그려지므로, 어느 슬라이더인지는 그려졌는지가 아니라 터치가 도착했는지로 정합니다. 리노가 같은 엔진의 Op15-c2s 빌드(`596e568`)로 폰에서 확인했고, ONextBox 빌드로는 아직 확인하지 않았습니다. 옵션은 시스템 UI의 제어 센터 페이지에 있고(리노 요청), 글라스 전체 스위치나 제어 센터 유리를 꺼도 순정 재질 위에서 동작합니다(`GlassLightField.aroundPlain`). 순정 재질에서의 동작은 폰에서 아직 확인하지 않았습니다.
- 글라스 옵션의 기본값은 리노가 쓰던 값입니다(12-30, `PanelSettings.kt`의 `DEFAULT_VALUES`). 마스터 스위치는 기본 꺼짐입니다. 저장된 값이 항상 우선하고, 기본값과 같은 값은 저장하지 않습니다. Op15-c2s 설정을 가져오던 버튼 두 개는 리노 요청으로 지웠습니다.
- 글라스의 모서리는 유리를 껐을 때의 순정 곡선을 따릅니다(12-30, 리노 요청). 순정 화면을 재 보니 알림은 28dp, 제어 센터 2x2는 40dp이고 둘 다 weight 3의 초타원이며, 원과 캡슐은 모치 모서리와 같습니다. `NativeLiquidGlass.kt`의 `stockCorner`가 순정 값을 읽고, LSPosed 로그에 "Stock corner:"로 남깁니다.
- CorePatch 갱신(PR 108), 유체 구름 재질(PR 110)

## 4. 지켜야 할 규칙

1. 답변, 커밋 메시지, 체크리스트는 한국어로 씁니다.
2. LSPosed에 남는 로그와 진단 출력은 지우지 않습니다.
3. 순정 부품을 쓸 수 있으면 비슷하게 그리지 말고 순정 부품을 씁니다.
4. 제어 센터 폴더의 밝은 반투명 유리 모양은 바꾸지 않습니다. 순정 타일 표면에 `ViewOutlineProvider`나 `clipToOutline`을 걸면 어두워집니다.
5. 폴더 변경은 immo에서 먼저 확인하고 ONextBox로 옮깁니다.
6. 설정 앱 애드온은 COUI 디자인만 쓰고, 앱을 여는 대신 설정 안에서 끝나게 합니다. 앱에 새 스위치를 넣으면 `SettingsAddonPages`에도 넣습니다.
7. 큰 화면 배치 변경은 그림을 먼저 보여 주고 확인받은 뒤 만듭니다.
8. 가로 배치 규칙:
   - 세로의 물리적 배치를 유지하고 아이콘만 세웁니다. 독은 오른쪽입니다.
   - 폴더 안 순서는 세로와 같습니다.
   - 순정 앱 서랍의 가로 카테고리는 추천 앱 8개를 한 줄에 놓고, 폴더 크기는 2×2로 고정합니다.
9. 새 작업 전에 `main`보다 앞선 브랜치가 있는지 봅니다. 새 소스를 `jangsangin-patch-1` 같은 브랜치에 올린 적이 있습니다.

## 5. 빌드와 설치

- **APK 만들기:** 저장소의 [Actions > Build](https://github.com/jangsangin/Seraphim_on2xtbox/actions/workflows/android-build.yml)에서 Run workflow를 누르고 브랜치와 `ci`를 고릅니다. PR이나 push만으로는 돌지 않습니다. 끝나면 실행 페이지 아래 Artifacts에서 `release.apk`를 받습니다.
- **서명:** 릴리스 서명용 Secrets가 없어 CI는 디버그 키로 서명합니다. `release` 채널 빌드는 Secrets를 넣기 전에는 실패합니다. 서명 키와 비밀번호는 저장소에 올리지 마세요.
- **설치 뒤:** 제어 센터 변경은 SystemUI를 재시작하고, 런처 변경은 재부팅하거나 런처를 강제 종료합니다.
- **로컬 빌드:** JDK 21과 Android SDK 37이 필요합니다. `./gradlew :app:testDebugUnitTest :app:assembleDebug`. 버전 번호 계산에 전체 git 기록이 필요하니 얕은 복제는 피하세요.
- **SDK 문제:** 37.0만 설치되는 환경이면 `release(37)`을 `release(37) { minorApiLevel = 0 }`으로 잠깐 바꿔 빌드하고, 커밋하지는 않습니다.

## 6. 문제가 생겼을 때

문제가 난 직후 LSPosed에서 로그 zip을 내보냅니다. 훅 로그는 `log/modules_*.log`, 강제종료는 `full.log`의 `FATAL EXCEPTION`에 있습니다. 로그의 시각과 설치한 APK 버전이 맞는지 먼저 봅니다.

| 증상 | 먼저 볼 것 |
|---|---|
| 런처 기능이 모두 꺼지고 가로 홈이 순정처럼 나옴 | `Hot reload failed; restart com.android.launcher`. 재부팅하면 돌아옵니다 |
| 여러 번 재시작한 뒤 기능이 모두 꺼짐 | `[SafeMode]`. 2분 안에 3번 강제종료되거나 4번 시작되면 그 부팅 동안 꺼지고, 재부팅하면 풀립니다 |
| 훅이 오류를 냄 | `[ProtectiveHooker] Exception in hooker` |
| 레일 미디어 카드가 순정과 다름 | `Rail embeds the SystemUI expanded media card`가 있는지 |
| 가로 배치가 이상함 | `Home rotation:`, `Landscape layout:`, `Landscape folders:`, `Landscape categories:` |

같은 로그 문장은 5초 안에 반복되면 생략됩니다. 한 번만 보인다고 한 번만 실행된 것은 아닙니다.

## 7. 코드를 고칠 때 알아 둘 것

- **난독화 이름:** 런처와 플러그인은 버전마다 짧은 이름이 바뀝니다. 이름 대신 모양, 문자열, 타입으로 찾고, 매개변수 순서도 확인합니다.
- **훅 설치 시점:** 훅을 설치하는 동안 대상 앱 클래스의 static 필드나 메서드를 건드리면 런처가 시작 때마다 죽을 수 있습니다. 콜백 안에서 늦게 읽습니다.
- **나중에 거는 훅:** 설치가 끝난 뒤 추가하는 훅은 `HotReloadLifecycle.registerReplay`나 `ModernHotReloadSession`으로 새 버전에서도 다시 걸어야 합니다. 빠뜨리면 PR 145의 문제가 재발합니다.
- **설정 저장:** 설정을 `persist.sys.oost.*` 시스템 속성으로 복사하지 않습니다. 속성 공간이 고갈될 수 있습니다.
- **null 비교:** Java에서 null일 수 있는 `Boolean`을 `==`, `!=`로 기본형과 비교하지 않습니다.
- **strings.xml:** 작은따옴표는 `\'`로 씁니다. 그대로 두면 빌드가 실패합니다.
- **내 기기 패널:** 플러그인마다 살아 있는 패널은 하나뿐입니다. 화면에 보이는 카드가 패널을 가져가야 합니다.

### 제어 센터를 immo와 맞출 때

- ONextBox에서 immo로: `dc9550c`까지 옮겼습니다(immo PR 34). 다음은 그 뒤 커밋부터입니다.
- immo에서 ONextBox로: immo 브랜치 `claude/my-device-corner`의 `dbccfba`까지 옮겼습니다.
- 파일별 3-way 병합(`git merge-file`)을 쓰고 패키지 이름을 바꿉니다. 로그 호출은 immo의 `moduleLog`와 ONextBox의 `ModernHookRuntime.log`가 짝입니다.
- 일부러 다르게 둔 것: 진입점(`ControlCentreModule`), 설정 화면(`PanelSettings`), 설정 키 이름, immo의 흰색 와이드 타일과 순정 타일 이름 설정

### 원본을 병합할 때

- ONextBox는 원본 `356ee11`까지 병합했고, 그 뒤 두 커밋(`bcbc300`, `ee2d691`)은 PR 110으로 옮겼습니다. 충돌은 원본을 기준으로 풀고, 제어 센터와 설정 애드온 같은 포크 기능이 빠지지 않았는지 확인합니다.
- immo의 다음 병합 기준은 원본 `immorgue/immo.yamada`의 `53ce96d`(1.0.180)입니다. 원본의 새 소스는 `main`이 아니라 `codex/yamada-*` 브랜치에 먼저 올라옵니다.
