# Tài Liệu Đặc Tả Yêu Cầu Sản Phẩm (PRD) — Wordway

## 1. Thông tin Quản trị Tài liệu (Document Control)

| Thuộc tính | Chi tiết |
| :--- | :--- |
| **Tên dự án / Sản phẩm** | **Wordway** — Học ngôn ngữ bằng cách nhìn, hỏi và nghe |
| **Phiên bản sản phẩm mục tiêu** | **Wordway v1.0** (phiên bản phát hành thống nhất; xây dựng tăng trưởng theo lộ trình cột mốc `M0`–`M6` ở mục 11) |
| **Mã tài liệu** | `PRD-WW-001` |
| **Phiên bản tài liệu** | `1.0` |
| **Trạng thái** | `Draft — Chờ review` |
| **Phân loại sản phẩm** | Ứng dụng di động học ngoại ngữ theo ngữ cảnh, ưu tiên chạy trên thiết bị (`On-device Contextual Language Learning App`) |
| **Đối tượng đọc tài liệu** | Product Manager, Mobile Engineers (Android/iOS), Backend Engineers, ML Engineers, QA, Product Designer, Pháp chế |
| **Ngôn ngữ & Khu vực vận hành** | Giao diện & ngôn ngữ mẹ đẻ `v1.0`: cố định tiếng Việt (`vi`, schema `Track` giữ cặp ngôn ngữ cho giai đoạn sau) · Thị trường ưu tiên: Việt Nam (Google Play & App Store) · Ngôn ngữ đích `v1.0`: Anh (ưu tiên đầu tiên), Nhật, Hàn, Trung, Pháp · Ngày học tính theo giờ địa phương thiết bị |
| **Phạm vi tài liệu** | Tài liệu đặc tả sản phẩm đồng bộ với [GLOSSARY.md](GLOSSARY.md) và các ADR kiến trúc (`docs/adr/0001`–`0013`); quyết định thiết kế tóm tắt ở mục 2.4, thuật ngữ miền ở mục 2.5 |

### Mục lục (Table of Contents)
- **Phần I — Đặc tả Sản phẩm & Yêu cầu**
  - [2. Tóm tắt Điều hành, Quyết định Thiết kế & Thuật ngữ Miền](#2-tóm-tắt-điều-hành-quyết-định-thiết-kế--thuật-ngữ-miền-executive-summary-decisions--glossary)
  - [3. Mục tiêu Kinh doanh & Chỉ số Đo lường Thành công](#3-mục-tiêu-kinh-doanh--chỉ-số-đo-lường-thành-công-goals--kpis)
  - [4. Phạm vi Sản phẩm](#4-phạm-vi-sản-phẩm-product-scope)
  - [5. Chân dung Người dùng & Ma trận Phân quyền](#5-chân-dung-người-dùng--ma-trận-phân-quyền-personas--rbac)
  - [6. Trải nghiệm Người dùng & Đặc tả Yêu cầu Chức năng](#6-trải-nghiệm-người-dùng--đặc-tả-yêu-cầu-chức-năng-ux-epics--acceptance-criteria)
- **Phần II — Kiến trúc Hệ thống, Dữ liệu & Tích hợp**
  - [7. Kiến trúc Hệ thống & Mô hình Dữ liệu Chuẩn](#7-kiến-trúc-hệ-thống--mô-hình-dữ-liệu-chuẩn-system-architecture--data-model)
  - [8. Đặc tả Hợp đồng Tích hợp (API Contracts)](#8-đặc-tả-hợp-đồng-tích-hợp-api-contracts)
- **Phần III — Phi chức năng, Rủi ro, Lộ trình & Phụ lục**
  - [9. Yêu cầu Phi chức năng (NFRs)](#9-yêu-cầu-phi-chức-năng-non-functional-requirements--nfrs)
  - [10. Giả định, Phụ thuộc, Rủi ro & Câu hỏi Mở](#10-giả-định-phụ-thuộc-rủi-ro--câu-hỏi-mở-assumptions-risks--open-questions)
  - [11. Lộ trình Triển khai & Cột mốc Bàn giao (`Wordway v1.0`)](#11-lộ-trình-triển-khai--cột-mốc-bàn-giao-release-milestones)
  - [Phụ lục A–D](#phụ-lục-a-so-sánh-wordway-và-xr-language-teacher)

---

## 2. Tóm tắt Điều hành, Quyết định Thiết kế & Thuật ngữ Miền (Executive Summary, Decisions & Glossary)

### 2.1. Tóm tắt sản phẩm (Executive Summary)
**Wordway** là ứng dụng di động học ngoại ngữ theo ngữ cảnh: người học hướng camera vào một vật thể, biển báo hay thực đơn, hỏi bằng giọng nói bằng tiếng mẹ đẻ, và nhận lại **Phản hồi** song ngữ được đọc thành tiếng cùng các **Thẻ** từ vựng hiển thị trên màn hình. Toàn bộ nhận diện hình ảnh, nhận dạng giọng nói, sinh nội dung và đọc thành tiếng chạy **ngay trên thiết bị** (**Chế độ Offline**), không cần mạng sau khi đã tải gói mô hình. Thiết bị cấu hình thấp, hoặc người học không muốn tải gói mô hình lớn, có thể chọn **Chế độ Cloud** chạy trên máy chủ với cùng giao diện và cùng dữ liệu thẻ — và chỉ bật khi người học đồng ý rõ ràng.

Wordway lấy cảm hứng trải nghiệm cốt lõi từ **XR Language Teacher**, bản demo mã nguồn mở (Apache 2.0) trong Google AI Edge Gallery, theo pipeline cục bộ bốn bước: (1) camera chụp khung hình trong khi micro ghi câu hỏi, (2) ASR chuyển giọng nói thành văn bản theo luồng, (3) Gemma 4 nhận văn bản và ảnh rồi trả về phản hồi có cấu trúc gắn nhãn ngôn ngữ cho từng đoạn, (4) TTS chọn giọng phù hợp để đọc từng đoạn trong khi giao diện hiển thị thẻ. Wordway là sản phẩm độc lập có thương hiệu riêng, mở rộng thành một hệ sinh thái học tập hoàn chỉnh cho bản **v1.0**: lịch ôn tập ngắt quãng, trang tiến độ với cấp độ XP bền vững, bộ 7 minigame dùng ảnh thật của người học, sửa ảnh & tách `ObjectSticker` ngay trên Chi tiết Thẻ, pipeline giọng nói ONNX cục bộ (`Supertonic 3`, `Zipformer-vi`, `Whisper-base`), mô-đun chấm điểm phát âm ở mức âm vị tách khỏi ASR, và **Moments** (gửi thẻ trực tiếp lên widget bạn bè kiểu Locket, đồng thời khám phá thẻ công khai của người khác qua **Discover**).

### 2.2. Vấn đề cần giải quyết (Problem Statement)
1. **Từ vựng tách rời thế giới thực**: Ứng dụng học ngoại ngữ phổ biến dạy theo danh sách chủ đề cố định. Gặp một biển hiệu hay món ăn lạ ngoài đời, người học vẫn phải tra từ điển thủ công.
2. **Dịch không phải là học**: Dịch bằng camera chỉ cho ra bản dịch, không giải thích cách đọc, ngữ cảnh dùng hay câu ví dụ, và không đưa từ vào lịch ôn, nên người học ít ghi nhớ.
3. **AI hội thoại phụ thuộc mạng và lộ dữ liệu**: Tính năng AI hiện nay thường cần mạng ổn định, tốn dữ liệu và gửi ảnh, giọng nói lên máy chủ. Khi đi du lịch hoặc ở vùng sóng yếu, trải nghiệm gián đoạn.
4. **Không rảnh tay để gõ**: Người học không muốn gõ phím khi đang bận tay, đang đi bộ hoặc đứng trước thứ cần hiểu ngay.

### 2.3. Giải pháp đề xuất (Proposed Solution)
Các mô hình đa phương thức nhỏ (Gemma 4, Gemini Nano) cùng ASR và TTS chạy trên NPU đã đủ nhanh cho trải nghiệm đàm thoại gần thời gian thực trên điện thoại (Google công bố TTS khởi phát khoảng 100 ms, ASR xử lý 3 giây âm thanh trong khoảng 300 ms trên NPU hiện đại; số liệu nhà cung cấp, cần đo lại ở M0). Suy luận cục bộ loại bỏ chi phí token trên máy chủ, phù hợp thị trường nhạy cảm về giá. **Wordway v1.0** cung cấp:
- **Hỏi đáp đa phương thức & đọc theo luồng**: Hai lượt xử lý song song giúp người học nghe ngay trong khi Thẻ ứng viên được trích xuất ở nền; hỗ trợ 3 kiểu hỏi `Chụp | Nói | Nhập` cùng pipeline giọng nói ONNX đa mô hình trên Android (`Supertonic 3` TTS, `Zipformer-vi` & `Whisper-base` ASR kèm RMS-VAD tự động chốt câu theo `ADR-0013`).
- **Thẻ, lịch ôn tập thống nhất, tiến độ & minigame**: Mỗi lượt hỏi trở thành tài sản ôn tập gắn với ảnh thật của người học; mọi Lượt nhớ (ôn tập, minigame, phát âm) dồn về một lịch ôn và Mức thuộc duy nhất.
- **Kiến trúc lai Offline/Cloud**: Một lớp trừu tượng `Engine` với hai bản triển khai (`LocalEngine` và `CloudEngine`), giao diện và dữ liệu thẻ không phụ thuộc chế độ.
- **Chấm điểm phát âm ở mức âm vị (PAM)**: Mô-đun chuyên biệt tách khỏi ASR, hiệu chỉnh trên dữ liệu người học tiếng Việt.
- **Moments & Discover**: Lớp xã hội tùy chọn, mỗi thẻ gửi đi luôn mang nội dung học, tách biệt hoàn toàn khỏi lõi offline.
- **Nền tảng sẵn sàng cho kính thông minh**: Giao diện ưu tiên âm thanh và lớp `Engine` tách biệt, chuẩn bị cho hướng mở rộng sang kính Android XR sau `v1.0`.

### 2.4. Quyết định thiết kế đã chốt (Design Decisions)
Các quyết định dưới đây khó đảo ngược và định hình nhiều phần của tài liệu (chi tiết đánh đổi ghi trong `docs/adr/0001`–`0013`). Khi cần thay đổi, phải cập nhật mục này và ADR tương ứng trước rồi mới sửa các phần liên quan.

| Mã | Quyết định | Hệ quả chính |
| :--- | :--- | :--- |
| **QĐ-01** | **Moment công khai chỉ hiển thị trong Discover & Circle đối xứng hai chiều** (`ADR-0004`). Phần xã hội chỉ gồm Moments; không có diễn đàn, bình luận, theo dõi, tin nhắn hay bảng xếp hạng. `Circle` là quan hệ bạn bè đối xứng hai chiều (`friendships`). | Người lạ không bao giờ lên widget (`F-80`); `ManualCard` không được đăng lên Discover (`F-86`); Moment công khai bắt buộc qua kiểm duyệt tự động và làm mờ khuôn mặt/biển số (`F-91`); Discover xếp hạng cục bộ theo lô trên thiết bị (`F-89`). |
| **QĐ-02** | **Tài khoản tùy chọn thống nhất một bước & xếp hạng độ tuổi cửa hàng phi-trẻ-em ở Wave 2** (`ADR-0012`, thay thế điều khoản cổng 16+/ngày sinh của `ADR-0004`). Tài khoản chỉ tạo khi bật Moments; đăng nhập hoặc tạo mới thống nhất trong một bước qua Email OTP / Google / Apple (`POST /api/moments/v1/sessions`, không SMS OTP, không yêu cầu nhập ngày sinh trong ứng dụng). | Lõi học và Chế độ Cloud không bao giờ yêu cầu Tài khoản. Bản Wave 1 (`WORDWAY_ENABLE_MOMENTS=false`) không có tài khoản hay lớp xã hội; bản Wave 2 (`WORDWAY_ENABLE_MOMENTS=true`) khai báo xếp hạng độ tuổi phi-trẻ-em 16+/17+ trên Google Play & App Store, không có tài khoản trẻ em, đồng thời duy trì đầy đủ báo cáo/chặn và kiểm duyệt UGC (`F-71`, `F-80`–`F-85`, Phụ lục C). |
| **QĐ-03** | **Monorepo duy nhất với KMP `shared` + UI native song song Android/iOS, máy chủ TypeScript Modular Monolith và container suy luận Python GPU** (`ADR-0001`, `ADR-0005`, `ADR-0008`). Toàn bộ domain, FSRS-5, SQLDelight, hàng đợi và `WordwayCore` (5 module theo miền + các `StateFlow` slice) nằm trong KMP `shared`; UI, Camera, Audio, AI adapters, làm mờ, Attestation, Push và Widget nằm ở tầng native; hợp đồng API/JSON Schema quản lý chung trong `contracts/`. | Android và iOS phát triển song song từ `M0`–`M1` không lệch logic; hai module máy chủ `Cloud`/`Moments` và Web Admin tối giản dùng chung hệ sinh thái TypeScript; Python GPU workers chỉ nhận việc từ hàng đợi nội bộ. |
| **QĐ-04** | **LiteRT / MediaPipe làm runtime AI Offline chuẩn cho cả Android và iOS** (`ADR-0002`). `ML Kit GenAI / AICore` trên Android chỉ đóng vai trò lớp tăng tốc tùy chọn cho flagship có hỗ trợ. | Phủ được điện thoại Android tầm trung tại Việt Nam không có AICore, giảm lệch hành vi giữa Android và iOS; quản lý phân phối gói mô hình 3 lớp trên cả hai nền tảng (`F-27`, mục 8.4). |
| **QĐ-05** | **Chế độ Cloud không Tài khoản, máy chủ stateless và bắt buộc App Attestation** (`ADR-0003`, `ADR-0013`). Mọi request `/api/cloud/v1` bắt buộc chứng thực Play Integrity (Android) / App Attest (iOS) gắn với `X-Device-Id`; máy chủ xóa media ngay sau từng lượt và client tự gửi kèm ngữ cảnh phiên ngắn hạn cho hỏi nối tiếp trên ảnh. | Ngăn bot/script đốt GPU mà vẫn giữ ẩn danh tuyệt đối không cần đăng nhập; đảm bảo cam kết không lưu lịch sử ảnh/âm thanh trên máy chủ (`F-41`). |
| **QĐ-06** | **Pipeline giọng nói ONNX đa mô hình thực tế, nhạc nền static `AudioTrack`, gỡ `Scenario` (`6.sqm`), nút tâm `Chụp` nổi, đổi ảnh/tách nhãn dán trên Chi tiết Thẻ & quả cầu chấm 3D** (`ADR-0013`). Android thực thi đầy đủ `Supertonic 3` (TTS 4 mô hình cho 5 ngôn ngữ `vi/en/ja/ko/fr`, tiếng Trung `zh` tự chuyển sang giọng hệ thống OS TTS), `Zipformer-vi` (Kaldi Fbank modified RNN-T) và `Whisper-base` (Log-Mel KV-cache) kèm RMS-VAD trên `onnxruntime-android` (gỡ `VieNeu-TTS` khỏi danh mục di động), thêm thẻ tải đúng 1 TTS + 1 ASR trong Onboarding `AI_SETUP` và nút `"Nghe thử"` trong Cài đặt; sửa vòng đời `AudioTrack` `MODE_STATIC` (`STATE_NO_STATIC_DATA` → `write()` → `STATE_INITIALIZED`) và nâng âm lượng nhạc nền (`0.45` / ducking `0.10`); gỡ hoàn toàn `Scenario` qua migration `6.sqm`; nâng nút `Chụp` nổi `54×54 dp/pt` (`+10 dp/pt`); thêm `"Đổi ảnh"` + `"Tách nhãn dán vật thể"` tại Chi tiết Thẻ; thay viền sáng bằng quả cầu chấm 3D Fibonacci `WordwayThinkingSphereOverlay`. | Mọi gói giọng nói di động chạy suy luận ONNX thật không nuốt lỗi; luồng học tập trung tinh gọn không còn phần hội thoại kịch bản dư thừa; đồng nhất UX giữa Android & iOS. |

### 2.5. Từ điển Thuật ngữ Miền Nghiệp vụ Chuẩn (`Ubiquitous Language`)
Toàn bộ dự án thống nhất bộ thuật ngữ dưới đây giữa giao diện tiếng Việt, tài liệu và định danh mã nguồn tiếng Anh (đồng bộ với [GLOSSARY.md](GLOSSARY.md)). Từ "chế độ" chỉ dùng cho `Chế độ xử lý`, không dùng cho cài đặt hay tính năng khác.

#### A. Lõi học tập
| Thuật ngữ Tiếng Việt | Định danh Tiếng Anh chuẩn (Code / DB / API) | Định nghĩa nghiệp vụ chính xác |
| :--- | :--- | :--- |
| **Người học** | `Learner` (`learner_profile`) | Người dùng Wordway. Có đúng một ngôn ngữ mẹ đẻ (khóa ở `vi` trong `v1.0`) và một hoặc nhiều Track. |
| **Track** | `Track` (`tracks`) | Cặp `(native_language, target_language)` của Người học, có Trình độ, Bộ sưu tập, lịch ôn và tiến độ riêng. Mỗi lúc chỉ một Track đang học. |
| **Trình độ** | `Level` (`A1`–`C1`) | Năng lực tự chọn của người học trong một Track. |
| **Lượt hỏi** | `Ask` (`asks`) | Một câu hỏi (nói hoặc gõ), thường kèm ảnh, gửi đi để nhận Phản hồi. |
| **Lượt hỏi chờ xử lý** | `QueuedAsk` (`asks.status = QUEUED`) | Lượt hỏi đã chụp ở Chế độ Cloud khi mất mạng, chờ trong hàng đợi cục bộ có giới hạn (`<= 10 lượt`, hết hạn `7 ngày`). |
| **Phản hồi** | `Response` (`responses`) | Câu trả lời song ngữ, đọc thành tiếng, chia đoạn gắn nhãn ngôn ngữ. |
| **Thẻ ứng viên** | `CardCandidate` | Thẻ tiềm năng trích từ Phản hồi; một Phản hồi cho ra không, một hoặc nhiều Thẻ ứng viên. |
| **Thẻ** | `Card` (`cards`) | Đơn vị từ vựng đã lưu: một Từ đã chuẩn hóa (`canonical_term`) với một Nghĩa (`Sense`) trong một Track. Mức thuộc và lịch ôn thuộc về Thẻ. |
| **Từ / Nghĩa** | `Term` / `Sense` | Từ hoặc cụm từ ở ngôn ngữ đích mà Thẻ dạy / một nghĩa cụ thể của Từ. Cùng Từ khác Nghĩa là Thẻ khác. |
| **Ảnh** | `Photo` (`card_photos`) | Ảnh nén (`<= 1080 px`, đã xóa EXIF) do người học chụp gắn với Thẻ. Một Thẻ giữ nhiều Ảnh, xoay vòng khi ôn/minigame với một ảnh bìa mặc định. |
| **Độ khó** | `Difficulty` (`A1`–`C2`) | Mức độ nâng cao của Từ trên Thẻ do mô hình ước lượng, người học sửa được; dùng để so với Trình độ. |
| **Thẻ chưa đầy đủ** | `IncompleteCard` (`cards.completeness = INCOMPLETE`) | Thẻ đã lưu nhưng chưa trích xuất đủ dữ liệu nền; không sinh Lượt nhớ, không vào ôn tập/minigame và không gửi được qua Moments. |
| **Thẻ tạo tay** | `ManualCard` (`cards.origin = MANUAL`) | Thẻ người học tự tạo không qua Phản hồi AI; dùng được cho học tập và Moment trực tiếp, nhưng không được đăng Moment công khai lên Discover. |
| **Bộ sưu tập** | `Collection` | Toàn bộ Thẻ đã lưu trong một Track. |
| **Chuyến đi / Chủ đề** | `Trip` (`trips`) / `Topic` (`topics`) | Nhóm thẻ do người học tạo có tên và ngày / phân loại chủ đề do mô hình gán, người học sửa được. |
| **Lượt nhớ** | `Recall` (`recalls`) | Một lần trả lời có chấm đúng/sai về một Thẻ, ghi nguồn (`REVIEW`, `MINIGAME`, `PRONUNCIATION`). Mọi Lượt nhớ dồn về lịch ôn FSRS-5 thống nhất có trọng số theo nguồn và chỉ giãn khoảng cách khi đến hạn. |
| **Mức thuộc** | `Mastery` (`NEW` / `LEARNING` / `MASTERED`) | Mức độ người học đã thuộc một Thẻ. Đạt `MASTERED` khi `interval >= 21 ngày` và có ít nhất một Lượt nhớ đạt ngoài `PRONUNCIATION`. |
| **Ngày học / Chuỗi ngày học** | `LearningDay` / `Streak` | Ngày dương lịch địa phương có ít nhất một Lượt nhớ hoặc một Thẻ được lưu / số Ngày học liên tiếp (một chuỗi chung cho mỗi Người học). |
| **Tiến trình XP** | `XpProgress` (`learner_profile.total_xp`) | Điểm kinh nghiệm tích lũy bền vững trên thiết bị qua lưu Thẻ, Lượt nhớ đạt và Minigame, quy đổi thành cấp độ (`Cấp 1, 2, 3...`, cần `100 × L` XP mỗi cấp), độc lập với Trình độ CEFR mục tiêu `Track.level` (`A1`–`C1`, `ADR-0012`). |

#### B. Xử lý, Phát âm & Thiết bị
| Thuật ngữ Tiếng Việt | Định danh Tiếng Anh chuẩn (Code / DB / API) | Định nghĩa nghiệp vụ chính xác |
| :--- | :--- | :--- |
| **Đọc thử / Chấm phát âm** | `PronunciationAttempt` / `PronunciationAssessment` | Một lần người học đọc Từ trên Thẻ / đánh giá mức âm vị của lần đọc đó so với Từ kỳ vọng. |
| **Mức phát âm** | `Band` (`GOOD` / `CLOSE` / `NEEDS_PRACTICE`) | Kết quả hiển thị cho người học: Tốt, Gần đúng, Cần luyện. |
| **Kiểm tra nhận từ** | `WordCheck` | Phương án dự phòng chỉ kiểm tra Từ có được nhận ra hay không; không bao giờ sinh Mức phát âm. |
| **Chế độ xử lý** | `ProcessingMode` (`OFFLINE` / `CLOUD`) | Nơi trả lời Lượt hỏi: trên thiết bị hoặc trên máy chủ Wordway (cần đồng ý rõ ràng). Khái niệm duy nhất được gọi là "chế độ". |
| **Nhóm thiết bị** | `DeviceTier` (`A` / `B` / `C`) | Phân loại khả năng phần cứng để đề xuất Chế độ xử lý; không mô tả lựa chọn của người học. |
| **Tiết kiệm pin / Rảnh tay** | `BatterySaver` / `HandsFree` | Cài đặt giảm tiêu hao pin / cài đặt điều khiển hoàn toàn bằng giọng nói. |

#### C. Moments & Tài khoản
| Thuật ngữ Tiếng Việt | Định danh Tiếng Anh chuẩn (Code / DB / API) | Định nghĩa nghiệp vụ chính xác |
| :--- | :--- | :--- |
| **Moments** | `Moments` | Lớp xã hội tùy chọn để gửi và nhận Thẻ; bật Moments là điều kiện duy nhất cần Tài khoản. |
| **Moment** | `Moment` (`moments`, `visibility = DIRECT / PUBLIC`) | Bản chụp cố định của một Thẻ (Từ, Nghĩa và một Ảnh, không có Mức thuộc hay bản ghi giọng người gửi; phát âm đọc bằng TTS trên máy người nhận). Lưu Moment tạo Thẻ độc lập. |
| **Moment trực tiếp / công khai** | `DirectMoment` / `PublicMoment` | Gửi cho bạn trong Vòng bạn bè (mặc định 7 ngày), hiển thị lên widget / người gửi chủ động mở từ Thẻ không phải `ManualCard`, hiện trong Discover sau kiểm duyệt (rút sau 90 ngày không có lượt lưu mới). |
| **Vòng bạn bè** | `Circle` (`friendships`, `friend_invites`) | Tập bạn bè **đối xứng hai chiều**, chỉ tham gia qua lời mời (giới hạn khoảng 20 bạn) của một Tài khoản. |
| **Discover** | `Discover` | Mục tùy chọn hiển thị Moment công khai của người lạ (kèm bộ thẻ mẫu chính chủ *"Từ Wordway"* giai đoạn đầu), tải theo lô 50 mục và xếp hạng cục bộ theo Chủ đề và Trình độ. |
| **Tài khoản** | `Account` (`accounts`) | Danh tính trên máy chủ Wordway, chỉ tạo khi bật Moments (`QĐ-02`, `ADR-0012`). Chế độ Cloud và lõi học ngoại tuyến không bao giờ cần Tài khoản. |

---

## 3. Mục tiêu Kinh doanh & Chỉ số Đo lường Thành công (Goals & KPIs)

### 3.1. Mục tiêu kinh doanh (Business Objectives)
- **BO-01 — Học từ thật trong vài giây**: Người học học được một từ hoặc cụm từ mới từ vật thể thật trong dưới `5 giây`, tính từ lúc thả nút hỏi đến lúc nghe âm thanh phản hồi đầu tiên.
- **BO-02 — Riêng tư và offline theo mặc định**: Chạy hoàn toàn offline sau khi tải gói mô hình; ảnh và giọng nói không rời khỏi thiết bị theo mặc định. Máy cấu hình thấp dùng Chế độ Cloud chỉ khi người học đồng ý rõ ràng.
- **BO-03 — Mỗi lượt hỏi là một tài sản ôn tập**: Thẻ được lưu vào lịch ôn tập ngắt quãng; trang tiến độ, chuỗi ngày học và minigame giữ người học quay lại mỗi ngày.
- **BO-04 — Đa ngôn ngữ trên một kiến trúc thống nhất**: Hỗ trợ người học Việt học tiếng Anh làm trọng tâm đầu tiên và mở rộng sang Nhật, Hàn, Trung, Pháp ngay trong `v1.0` mà không thay đổi luồng chính.
- **BO-05 — Luyện nói đúng hơn**: Phản hồi phát âm ở mức âm vị do mô-đun chấm riêng (PAM) đảm nhiệm, chỉ bật khi đạt tiêu chí chất lượng trên dữ liệu người học Việt.
- **BO-06 — Vòng lặp xã hội gắn với nội dung học**: Người học gửi Thẻ cho bạn bè lên widget màn hình chính và khám phá Thẻ công khai cùng chủ đề qua Discover; mọi Moment luôn mang giá trị học tập.
- **BO-07 — Sẵn sàng cho kính thông minh**: Giữ kiến trúc ưu tiên âm thanh và lớp `Engine` tách biệt để mở rộng sang kính Android XR sau `v1.0`.

### 3.2. Chỉ số đo lường thành công (Success Metrics & Guardrails)
Đo trong 90 ngày đầu sau khi phát hành chính thức **Wordway v1.0**; toàn bộ con số là mục tiêu khởi điểm và được hiệu chỉnh lại sau dữ liệu beta (`M3` và `M6`).

| Nhóm chỉ số | Chỉ số cụ thể (KPI / SLA) | Mục tiêu nghiệm thu |
| :--- | :--- | :--- |
| **Kích hoạt** | Tỷ lệ người học hoàn tất thiết lập (tải mô hình hoặc đồng ý Cloud) và hỏi lượt đầu tiên | **`>= 60%`** |
| **Tương tác** | Số lượt hỏi trung bình mỗi người học hoạt động mỗi tuần | **`>= 15`** |
| **Giữ chân** | Giữ chân ngày 7 (Day-7 Retention) | **`>= 25%`** |
| **Giá trị học tập** | Tỷ lệ Thẻ được lưu và có ít nhất một Lượt nhớ | **`>= 40%`** |
| **Chất lượng nội dung** | Tỷ lệ Phản hồi được đánh giá hữu ích (thích/không thích, `F-15`) | **`>= 85%`** |
| **Hiệu năng Offline** | Độ trễ đến âm thanh đầu tiên ở Chế độ Offline | **`P50 < 3 giây`, `P90 < 5 giây`** |
| **Chế độ Cloud** | Tỷ lệ người học Nhóm thiết bị C hoàn thành lượt hỏi đầu tiên; tỷ lệ yêu cầu Cloud thành công | **`>= 50%`; `>= 99%`** |
| **Ổn định** | Tỷ lệ phiên không treo hoặc đóng đột ngột (crash-free sessions) | **`>= 99%`** |
| **Tiến độ** | Tỷ lệ người học hoạt động mở trang tiến độ ít nhất một lần mỗi tuần | **`>= 50%`** |
| **Minigame** | Số ván minigame trung bình mỗi người học hoạt động mỗi tuần | **`>= 6`** |
| **Phát âm** | Tỷ lệ người học dùng "Đọc thử" ít nhất 1 lần/tuần; tỷ lệ bấm "Chấm chưa đúng" (`F-70`) | **`>= 30%`; `< 10%`** |
| **Moments trực tiếp** | Tỷ lệ người học đã bật Moments gửi >= 1 thẻ/tuần; số bạn trung bình trong Vòng; tỷ lệ lưu Moment nhận được | **`>= 30%`; `>= 3`; `>= 40%`** |
| **Discover** | Tỷ lệ Moment công khai được gợi ý mà người xem lưu về | Chốt ngưỡng sau dữ liệu beta `M6` |
| **An toàn** | Thời gian xử lý báo cáo vi phạm của `MODERATOR` | **`P90 < 24 giờ`** |

---

## 4. Phạm vi Sản phẩm (Product Scope)

### 4.1. Trong phạm vi `Wordway v1.0` (In-Scope)
1. **Ứng dụng di động đa nền tảng**: Android (Jetpack Compose) và iOS (SwiftUI), dùng chung lõi nghiệp vụ Kotlin Multiplatform (`QĐ-03`).
2. **Lõi học trên thiết bị**: Lượt hỏi bằng camera và giọng nói (kèm 3 gói giọng nói ONNX cục bộ `Supertonic 3`, `Zipformer-vi`, `Whisper-base` theo `ADR-0013`), Phản hồi song ngữ, Thẻ (cùng sửa ảnh & tách `ObjectSticker` ngay trên Chi tiết Thẻ), Bộ sưu tập, lịch ôn tập ngắt quãng, trang tiến độ, bộ 7 minigame, chấm phát âm (PAM cho tiếng Anh); chạy hoàn toàn offline ở Chế độ Offline.
3. **Ngôn ngữ**: `v1.0` khóa giao diện và ngôn ngữ mẹ đẻ là tiếng Việt (`vi`); hỗ trợ 5 ngôn ngữ đích (`Anh`, `Nhật`, `Hàn`, `Trung`, `Pháp`) trên cùng kiến trúc Track lưu cặp `(native_language, target_language)` để mở rộng sau `v1.0` (chấm phát âm bật trước cho tiếng Anh).
4. **Quản lý gói mô hình & bản demo**: Đánh giá thiết bị, tải/tạm dừng/tiếp tục/kiểm tra checksum/xóa gói mô hình, bản demo giới hạn trong lúc tải gói.
5. **Máy chủ Chế độ Cloud**: API nhận Lượt hỏi và lần Đọc thử, suy luận trên GPU bằng cùng họ mô hình, trả về cùng lược đồ như Chế độ Offline; định danh bằng mã thiết bị ẩn danh; công cụ cấu hình hạn mức/metrics cho `ADMIN`.
6. **Máy chủ Moments & Discover**: Tài khoản tùy chọn đăng nhập/tạo mới thống nhất một bước (`ADR-0012`, phát hành Wave 2 với xếp hạng độ tuổi cửa hàng phi-trẻ-em 16+/17+), Vòng bạn bè, gửi/lưu/thu hồi Moment trực tiếp, widget màn hình chính (Android & iOS), thông báo đẩy, Moment công khai và Discover xếp hạng trên thiết bị.
7. **An toàn, kiểm duyệt & vận hành**: Làm mờ tự động khuôn mặt/biển số trên thiết bị, kiểm duyệt tự động ảnh/văn bản, hàng chờ báo cáo và công cụ xử lý/khóa tài khoản cho `MODERATOR`.

### 4.2. Ngoài phạm vi `Wordway v1.0` (Out-of-Scope)
1. **Giáo trình, bài kiểm tra xếp lớp, chứng chỉ**: Kết quả chấm phát âm chỉ là gợi ý luyện tập, không phải bài kiểm tra năng lực.
2. **Mạng xã hội mở rộng**: Không có diễn đàn, bình luận, hỏi đáp, theo dõi, tin nhắn riêng hay phát trực tiếp (`QĐ-01`).
3. **Bảng xếp hạng**: Không so sánh thành tích giữa người học, kể cả trong Vòng bạn bè; chỉ có huy hiệu và cột mốc cá nhân.
4. **Trải nghiệm và tài khoản trẻ em**: Không có chế độ gia đình/trẻ em hay luồng đồng ý phụ huynh; bản Wave 2 bật Moments áp dụng xếp hạng độ tuổi cửa hàng phi-trẻ-em 16+/17+ (`QĐ-02`, `ADR-0012`).
5. **Tài khoản bắt buộc cho lõi học hoặc Cloud**: Lõi học và Chế độ Cloud không bao giờ yêu cầu Tài khoản.
6. **Tính năng cloud chạy ngầm bắt buộc**: Chế độ Cloud, Moments và Discover đều là tùy chọn (opt-in), tắt mặc định.
7. **Đồng bộ Thẻ giữa nhiều thiết bị (E2EE Sync)**: Để sang giai đoạn sau `v1.0` (mục 11.2) nhằm giữ đơn giản và tránh xung đột với nguyên tắc không yêu cầu Tài khoản cho lõi học.
8. **Hệ thống thanh toán / gói đăng ký trả phí**: Chưa bao gồm luồng thanh toán trong `v1.0` (chính sách thương mại hóa được chốt ở Câu hỏi mở #3).
9. **Phát hành trên kính thông minh Android XR**: Chỉ chuẩn bị kiến trúc nền; ứng dụng kính là hướng phát triển sau `v1.0` (mục 11.2).

---

## 5. Chân dung Người dùng & Ma trận Phân quyền (Personas & RBAC)

### 5.1. Chân dung người học (Learner Personas)

| Chân dung | Mô tả | Nhu cầu chính |
| :--- | :--- | :--- |
| **Linh, 24 tuổi, nhân viên văn phòng** | Học tiếng Anh để thăng tiến, hay gặp tài liệu và thực đơn nước ngoài | Hiểu nhanh thứ đang nhìn thấy, nhớ từ lâu hơn, luyện nói và ôn vào các khoảng trống trong ngày |
| **Minh, 30 tuổi, du lịch bụi** | Đi nước ngoài nhiều, sóng yếu, hay đổi múi giờ, không muốn tốn roaming | Dịch biển báo, thực đơn, nhãn sản phẩm offline, gom thẻ theo chuyến đi và biết cách phát âm |
| **Cô Hà, 40 tuổi, phụ huynh** | Cùng con học tiếng Anh tại nhà trên điện thoại của mình | Chỉ vào đồ vật quanh nhà để dạy con, giao diện sạch, không quảng cáo (không dùng tài khoản riêng cho trẻ em) |
| **Người học hạn chế thị giác hoặc bận tay** | Cần thao tác bằng giọng nói và nghe rõ ràng | Điều khiển rảnh tay, hỗ trợ trình đọc màn hình, phản hồi âm thanh rõ |

Nhóm ưu tiên hàng đầu là Linh và Minh: người học tự chủ, dùng điện thoại tầm trung đến cao cấp tại Việt Nam.

### 5.2. Vai trò hệ thống (System Roles)

| Vai trò | Định danh hệ thống | Mục tiêu & Trách nhiệm cốt lõi | Phạm vi dữ liệu |
| :--- | :--- | :--- | :--- |
| **Người học** | `LEARNER` | Dùng toàn bộ lõi học ở Chế độ Offline hoặc Cloud; không có Tài khoản. | **Thiết bị** — dữ liệu học chỉ nằm trên máy; với Cloud, máy chủ chỉ xử lý yêu cầu theo mã thiết bị ẩn danh rồi xóa ngay. |
| **Người học có Tài khoản** | `ACCOUNT_LEARNER` | Người học đã bật Moments ở bản Wave 2: quản lý Vòng bạn bè, gửi/lưu/thu hồi Moment, bật Discover, báo cáo và chặn. | **Tài khoản** — Moment đã gửi/nhận, Vòng bạn bè của mình; Bộ sưu tập vẫn chỉ nằm trên thiết bị. |
| **Kiểm duyệt viên** | `MODERATOR` | Xử lý hàng chờ báo cáo và nội dung gắn cờ, ẩn Moment, cảnh cáo hoặc khóa Tài khoản vi phạm. | **Kiểm duyệt** — Moment bị báo cáo/gắn cờ và metadata liên quan; không xem Bộ sưu tập hay dữ liệu Cloud. |
| **Quản trị viên vận hành** | `ADMIN` | Cấu hình hạn mức Cloud, phiên bản mô hình/API, ngưỡng `DeviceTier`, theo dõi chi phí và số liệu vận hành ẩn danh. | **Vận hành** — cấu hình hệ thống và số liệu kỹ thuật ẩn danh; không truy cập ảnh, âm thanh hay nội dung câu hỏi. |

### 5.3. Tác nhân hệ thống máy (Machine Principals)
- **`DEVICE_CLIENT`**: Ứng dụng gọi API Chế độ Cloud bằng mã thiết bị ẩn danh (`X-Device-Id`, UUID ngẫu nhiên sinh khi cài đặt) kèm `X-App-Version` và chứng thực ứng dụng bắt buộc (**Play Integrity API** trên Android / **App Attest** trên iOS); dùng cho chống lạm dụng và hạn mức ngày (`F-40`, `QĐ-05`).
- **`ACCOUNT_SESSION`**: Ứng dụng gọi API Moments bằng token phiên của Tài khoản (`Authorization: Bearer <token>`).
- **`INFERENCE_WORKER`**: Container suy luận Python (Gemma 4, Parakeet, PAM) chỉ nhận tác vụ từ hàng đợi nội bộ của module Cloud, không mở ra Internet và không ghi ảnh hay âm thanh xuống ổ đĩa bền vững.

### 5.4. Ma trận phân quyền tổng quát (RBAC Matrix)

| Nhóm chức năng | `LEARNER` | `ACCOUNT_LEARNER` | `MODERATOR` | `ADMIN` |
| :--- | :---: | :---: | :---: | :---: |
| Lõi học trên thiết bị (hỏi đáp, thẻ, ôn tập, minigame, tiến độ, phát âm) | Toàn quyền | Toàn quyền | — | — |
| Chế độ Cloud (sau khi đồng ý) | Có, theo hạn mức thiết bị | Có, theo hạn mức thiết bị | — | Cấu hình hạn mức |
| Gửi Moment trực tiếp & quản lý Vòng bạn bè | — | Toàn quyền trên của mình | — | — |
| Gửi Moment công khai & xem Discover | — | Khi tự bật | — | — |
| Lưu Moment nhận được, báo cáo & chặn người dùng | — | Có | — | — |
| Hàng chờ kiểm duyệt, ẩn Moment, khóa/mở Tài khoản vi phạm | — | — | Toàn quyền | Xem nhật ký |
| Cấu hình phiên bản mô hình, API, ngưỡng `DeviceTier` | — | — | — | Toàn quyền |
| Số liệu kỹ thuật ẩn danh (độ trễ, mã lỗi, chi phí mỗi lượt) | — | — | — | Toàn quyền |
| Ảnh, âm thanh, nội dung câu hỏi của người học | Chỉ trên thiết bị | Chỉ trên thiết bị | — | — |

---

## 6. Trải nghiệm Người dùng & Đặc tả Yêu cầu Chức năng (UX, Epics & Acceptance Criteria)

### 6.1. Hành trình Cốt lõi & Kiến trúc Giao diện (Core User Journey & Information Architecture)

#### Hành trình cốt lõi (7 bước)
1. **Thiết lập lần đầu**: Mở ứng dụng không qua màn hình đăng nhập. Chọn ngôn ngữ mẹ đẻ, ngôn ngữ đích và Trình độ (tạo Track đầu tiên); ứng dụng đánh giá thiết bị và đề xuất Chế độ xử lý (Offline tải gói qua Wi-Fi — có thể dùng thử Bản demo trong lúc chờ — hoặc Cloud kèm màn đồng ý `F-34`).
2. **Mở & hướng camera**: Màn hình Camera hiển thị ngay lập tức; người học hướng vào vật thể, biển báo hay thực đơn (hoặc chọn ảnh thư viện, hoặc đặt câu hỏi bằng giọng nói/văn bản).
3. **Đặt câu hỏi**: Giữ nút micro (hoặc gõ phím / nói từ đánh thức) và hỏi bằng tiếng mẹ đẻ, ví dụ *"Cái này gọi là gì?"*.
4. **Nghe Phản hồi song ngữ**: Giọng đọc đổi ngôn ngữ ngay trong câu, bản chép lời trượt lên từ đáy và tô sáng từ đang đọc.
5. **Xem & tương tác Thẻ ứng viên**: Thẻ nổi trên khung camera với Từ, phiên âm, Nghĩa, câu ví dụ, Ảnh, nút nghe lại và nút **"Đọc thử"** (với ngôn ngữ hỗ trợ chấm phát âm).
6. **Lưu & chia sẻ Thẻ**: Lưu vào Bộ sưu tập bằng một chạm (tự lưu tắt mặc định). Nếu đã bật Moments, nút **"Gửi bạn"** nằm cạnh nút lưu (có thêm công tắc "Công khai" tách biệt, tắt mặc định).
7. **Ôn tập & theo dõi tiến độ**: Ôn lại bằng thẻ có ảnh thật của chính mình hoặc chơi ván minigame 1–3 phút; mọi Lượt nhớ cập nhật chung lịch ôn và trang Tiến độ.

#### Kiến trúc Thông tin & Bản đồ Màn hình (Information Architecture — `ADR-0012`, `ADR-0013`)
Phong cách Tactile Crisp ấm áp (bảng màu kem–cam–xanh lá, chữ thương hiệu `WORDWAY`), thao tác một tay với thanh điều hướng đáy gắn liền (`WordwayBottomNavBar` / `WordwayBottomTabBar`) gồm **5 nút** (`Trang chủ · Học tập · Chụp [giữa, mặc định] · Moments · Cài đặt`), hoặc **4 nút** (`Trang chủ · Học tập · Chụp · Cài đặt`) khi `enableMoments = false` ở bản Wave 1, nổi bật với nút trung tâm **`Chụp` 3D màu cam cháy `54×54 dp/pt` nhô cao `10 dp/pt`** kèm biểu tượng máy ảnh trắng `28 dp/pt` (`ADR-0013`). Thương hiệu và tài sản hình ảnh hoàn toàn độc lập với Google.

| Màn hình / Tab | Vai trò & Thành phần giao diện chính |
| :--- | :--- |
| **Thiết lập lần đầu (Onboarding)** | Wizard 7/8 bước một quyết định mỗi màn hình (chọn ngôn ngữ đích, Trình độ `A1`–`C1`, `Persona`, mục tiêu phút/ngày `dailyGoalMinutes`, quyền Camera/Micro, bước `AI_SETUP` tải lõi Gemma 4 kèm mục **`"Giọng nói ngoại tuyến (TTS & ASR)"`** cho 1 gói TTS `Supertonic 3` + 1 gói ASR `Zipformer-vi`/`Whisper-base` theo `ADR-0013`, và tùy chọn tài khoản khi bật Moments). Không bắt buộc đăng nhập; bấm *"Đã có tài khoản? Đăng nhập"* hoặc *"Tạo tài khoản Moments"* mở lớp phủ xác thực toàn màn hình không phá hủy (`← Quay lại` + phím Back Android), giữ nguyên bước hiện tại và mọi lựa chọn nếu người học quay lại (`ADR-0012`). |
| **Tab 1: Trang chủ (`Home` & Tiến độ)** | Thanh trạng thái gọn ở đầu trang (`Track.level` ví dụ `EN · B2`, huy hiệu chuỗi `Streak`, mục tiêu ngày tính theo `dailyGoalMinutes`); thẻ anh hùng **Tiến độ học** (`7 / 15 / 30 ngày`, `Từ đã lưu / Đã nhớ / Đang học`, biểu đồ cột `T2–CN`, tỷ lệ nhớ và lối mở nhanh phiên Ôn tập); phía dưới là lưới **Vừa học gần đây**, chủ đề yếu, thanh cấp độ **`XpProgress`** (`Cấp N · X/Y XP`) và 4 **Cột mốc cá nhân** tự nâng bậc theo `Track.level`. |
| **Tab 2: Học tập (`Bộ thẻ` · `Ôn tập` · `Trò chơi`)** | Thanh chuyển 3 phân mục thống nhất (`ADR-0012`, `ADR-0013`): **Bộ thẻ** (lọc Chuyến đi, Chủ đề, Mức thuộc, Thẻ chưa đầy đủ, nút tạo `ManualCard`, và sheet Chi tiết Thẻ gọn ngang `96×96` chạm phóng to toàn màn hình + nút **`"Đổi ảnh"`** chỉnh ảnh hiện tại/chọn Thư viện/chụp mới qua `WordwayPhotoCropSheet` hỗ trợ cắt tròn & **`"Tách nhãn dán vật thể"`** đồng nhất Android/iOS + phát âm + lịch FSRS + nút *"Gửi bạn"*), **Ôn tập** (lịch FSRS-5, chấm 3 `Band` PAM/WordCheck), và **Trò chơi** (7 minigame dùng ảnh thật kèm nhạc nền liền mạch `0.45` / ducking `0.10`). Thanh đầu trang và thanh điều hướng đáy tự ẩn khi đang trong phiên Ôn tập hoặc ván Minigame. |
| **Tab 3 (Giữa, Mặc định): Chụp (`Camera` / `Ask`)** | Khung camera toàn màn hình tối với thanh kính trên cùng (`Chế độ xử lý` `Offline`/`Cloud`, `Persona`, `Track`, chỉ báo hàng đợi `QueuedAsk`), thanh chọn 3 kiểu hỏi **`Chụp | Nói | Nhập`** (`AskInputStyle`, không gọi là "chế độ"), mẫu **Demo ngoại tuyến (`F-30`)**; quả cầu hạt chấm 3D Fibonacci 60 fps ở tâm màn hình (`WordwayThinkingSphereOverlay` ~180 chấm, hỗ trợ Reduce Motion, `ADR-0013`) kèm dòng trạng thái tiếng Việt theo `ThinkingStage` thực và nút `"Hủy"` gọn ở đáy khi AI đang suy luận; kết quả Lượt hỏi tinh gọn thành **1 thẻ từ vựng + 2 hành động** (*"Hỏi ảnh mới"* và *"Lưu vào Bộ thẻ"* / *"Đã lưu ✓"*). |
| **Tab 4: Moments** *(Wave 2, `WORDWAY_ENABLE_MOMENTS=true`)* | Khi chưa đăng nhập: màn hình xác thực thống nhất một bước (**"Đăng nhập hoặc tạo Moments"** — Email OTP ở trên + `"— hoặc —"` + Google một chạm và Apple đồng trọng lượng trên iOS, tự động đăng nhập hoặc tạo tài khoản mới qua `POST /api/moments/v1/sessions`, không có cổng 16+/ngày sinh trong ứng dụng). Khi đã đăng nhập gồm **Bạn bè (`Circle`)** (mã mời đối xứng tối đa 20 bạn, gửi/nhận `DirectMoment` lên widget) và **Khám phá (`Discover`)** *(tắt mặc định)* dạng chồng thẻ xếp hạng cục bộ trên thiết bị, chỉ có nút **Lưu** và **Báo cáo**. |
| **Tab 5: Cài đặt (`Settings`)** | Nằm cố định ở vị trí cuối thanh điều hướng đáy (`ADR-0012`), gom chuẩn 5 nhóm đồng nhất Android/iOS: `Học tập` (`Track`/`Level`/`Persona`/`dailyGoalMinutes`), `Âm thanh & Trải nghiệm`, `AI & Gói ngoại tuyến` (`ProcessingMode`, đồng ý/rút đồng ý Cloud `F-34`, gói Gemma 4 & 3 gói giọng nói ONNX trực tiếp từ HuggingFace `Supertonic 3` / `Zipformer-vi` / `Whisper-base` kèm tự kích hoạt & nút **`"Nghe thử"`** theo `ADR-0013`, `BatterySaver`), `Moments & Quyền riêng tư`, và `Thông tin & Pháp lý`. |

### 6.2. Quy ước Ưu tiên & Mã Truy vết
- **Ưu tiên thống nhất cho `Wordway v1.0`**:
  - **`P0`**: Bắt buộc phải hoàn thành trước khi phát hành `Wordway v1.0`.
  - **`P1`**: Nên có trong `Wordway v1.0` (có thể lược bớt có kiểm soát nếu rủi ro tiến độ).
  - **`P2`**: Tùy chọn mở rộng (làm khi còn dư nguồn lực hoặc chuyển sang sau `v1.0`).
- **Mã truy vết tuần tự**: Yêu cầu chức năng (`F-01`–`F-92`) và Ngoại lệ (`EC-01`–`EC-42`) đánh số liên tục theo thứ tự EPIC-01 → EPIC-08. Mọi ngoại lệ `P0` phải có ít nhất một ca kiểm thử tự động hoặc thủ công đạt trước khi đóng cột mốc tương ứng.

---

### EPIC-01: Thu nhận, Hỏi đáp & Đọc thành tiếng (`Capture, Ask & Response`)

#### Mô tả nghiệp vụ
Thu khung hình và câu hỏi của người học, gửi qua lớp `Engine`, nhận Phản hồi song ngữ có gắn nhãn ngôn ngữ và đọc thành tiếng theo luồng ngay lập tức, đồng thời trích xuất Thẻ ứng viên ở lượt xử lý nền thứ hai.

#### User Stories tiêu biểu
- **US-01.1**: Là một `LEARNER`, tôi muốn hướng camera vào một vật và hỏi bằng tiếng Việt *"Cái này gọi là gì?"* để nghe ngay tên tiếng Anh, cách đọc và ví dụ mà không phải gõ phím.
- **US-01.2**: Là một `LEARNER` đứng trước thực đơn nhiều món, tôi muốn chọn từ mình muốn học trong danh sách Thẻ ứng viên thay vì để ứng dụng tự chọn.
- **US-01.3**: Là một `LEARNER` ở nơi ồn hoặc đã từ chối quyền micro, tôi muốn gõ câu hỏi hoặc chọn ảnh từ thư viện để vẫn học được.

#### Yêu cầu chi tiết
1. **Thu nhận đầu vào**:
   - **F-01** `P0` — Hiển thị camera ngay khi mở ứng dụng và chụp khung hình tại thời điểm người học bắt đầu hỏi.
   - **F-02** `P0` — Ghi âm kiểu nhấn giữ để nói, thả để gửi; hiển thị chỉ báo mức âm lượng.
   - **F-03** `P0` — ASR chạy theo luồng, hiển thị bản chép lời ngay khi người học đang nói.
   - **F-04** `P1` — Cho phép nhập câu hỏi bằng bàn phím khi môi trường ồn hoặc không tiện nói.
   - **F-05** `P1` — Cho phép chọn ảnh từ thư viện thay vì chụp trực tiếp.
   - **F-06** `P2` — Từ đánh thức *"Này Wordway"* và cài đặt Rảnh tay (`HandsFree`) điều khiển hoàn toàn bằng giọng nói (tùy chọn, tắt mặc định).
2. **Hiểu & sinh nội dung**:
   - **F-07** `P0` — Gửi ảnh và bản chép lời cho mô hình đa phương thức qua lớp `Engine` (`LocalEngine` hoặc `CloudEngine`, mục 7.4).
   - **F-08** `P0` — Mô hình trả về Phản hồi có cấu trúc, gắn nhãn ngôn ngữ cho từng đoạn để TTS chọn giọng chính xác.
   - **F-09** `P0` — Nhận diện được vật thể thông dụng và chữ in trên biển báo, thực đơn, nhãn sản phẩm.
   - **F-10** `P0` — Trích xuất dữ liệu có cấu trúc cho Thẻ ứng viên (Từ, phiên âm, Nghĩa, ví dụ, loại từ, Chủ đề, Độ khó `A1`–`C2`) ở lượt xử lý nền thứ hai, không làm chậm việc đọc Phản hồi.
   - **F-11** `P0` — Khi không chắc chắn, mô hình nói rõ mức tự tin thấp thay vì bịa, và gợi ý chụp lại ở góc khác.
   - **F-12** `P1` — Điều chỉnh độ khó của giải thích và câu ví dụ theo Trình độ của Track (`A1`–`C1`).
   - **F-13** `P1` — Hỗ trợ câu hỏi nối tiếp có ngữ cảnh trong cùng phiên (*"Còn cái bên cạnh thì sao?"*, *"Đọc chậm lại"*), giới hạn cửa sổ ngắn hạn tối đa `3 lượt` nối tiếp trên cùng một ảnh. Ở Chế độ Cloud, máy chủ giữ trạng thái stateless và thiết bị gửi kèm lại ảnh gốc cùng lịch sử văn bản của phiên (`QĐ-05`).
   - **F-15** `P1` — Nút đánh giá hữu ích (thích/không thích) và báo lỗi nội dung AI ngay trên Phản hồi; chỉ gửi kèm ảnh hoặc câu hỏi khi người học chủ động đồng ý.
   *(Ghi chú: Luồng đóng vai `F-14` trước đây đã được loại bỏ hoàn toàn khỏi sản phẩm theo `ADR-0013` và migration `6.sqm` để tập trung 100% vào học từ vựng theo ngữ cảnh camera/ảnh thật.)*
3. **Đọc thành tiếng (TTS)**:
   - **F-16** `P0` — TTS bắt đầu đọc ngay khi các đoạn đầu tiên của Phản hồi đã về, không chờ sinh xong toàn bộ.
   - **F-17** `P0` — Đổi giọng và âm sắc theo nhãn ngôn ngữ ngay trong cùng một câu.
   - **F-18** `P0` — Nút nghe lại, đọc chậm và đọc từng từ.
   - **F-19** `P1` — Chọn giọng đọc và tốc độ đọc trong cài đặt.
   - **F-20** `P1` — Tùy chọn tự phát lại Phản hồi (bật/tắt).
4. **Ngoại lệ EPIC-01**:
   - **EC-01** `P0` — Từ chối quyền camera hoặc micro: giải thích lý do và dẫn tới cài đặt hệ thống; vẫn dùng được bằng ảnh thư viện (`F-05`) và gõ phím (`F-04`).
   - **EC-02** `P0` — Ảnh quá mờ, quá tối hoặc không có vật thể rõ: không sinh Thẻ ứng viên; gợi ý chụp lại (gần hơn, thêm sáng), phù hợp `F-11`.
   - **EC-03** `P0` — Ảnh có nhiều vật hoặc nhiều đoạn chữ: hiển thị nhiều Thẻ ứng viên để người học chọn, không tự chọn thay và không tự lưu.
   - **EC-04** `P1` — Ảnh có khuôn mặt, giấy tờ tùy thân hoặc thẻ ngân hàng: phát hiện trên thiết bị; Chế độ Offline cho lưu Thẻ không kèm ảnh; Chế độ Cloud cảnh báo trước khi gửi và gợi ý tự động làm mờ hoặc chọn ảnh khác.
   - **EC-05** `P0` — Câu hỏi rỗng, quá ngắn, bị ngắt hoặc môi trường rất ồn: ASR trả rỗng hoặc độ tin cậy thấp thì hỏi lại hoặc mời gõ phím; không gửi câu rỗng cho mô hình.
   - **EC-06** `P1` — Nói trộn tiếng mẹ đẻ và ngôn ngữ đích: tự nhận ngôn ngữ hoặc cho chọn ngôn ngữ câu hỏi; không chắc thì hỏi lại thay vì đoán.
   - **EC-07** `P1` — Câu hỏi không liên quan đến ảnh hoặc ngoài mục đích học: trả lời ngắn gọn và đưa người học về việc học từ vựng; không bịa nội dung.
   - **EC-08** `P1` — Chữ thuộc hệ chữ khác, viết tay, nghiêng hoặc ngược: nhận diện được thì dạy; không chắc thì nêu mức tự tin thấp và đề nghị chụp lại.
   - **EC-09** `P1` — Nhãn ngôn ngữ sai hoặc thiếu gói giọng đọc cho ngôn ngữ đích: TTS dùng giọng mặc định, hoặc chỉ hiển thị chữ và báo thiếu gói giọng kèm lối tắt tải (`F-27`).

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-01.1 (Đọc theo luồng trước khi sinh xong)**:
  - *Given* Người học ở Chế độ Offline trên thiết bị Nhóm A vừa thả nút nói sau câu hỏi *"Cái này gọi là gì?"*,
  - *When* mô hình sinh xong đoạn đầu tiên của Phản hồi nhưng chưa sinh xong toàn bộ,
  - *Then* TTS bắt đầu đọc đoạn đầu tiên bằng giọng đúng nhãn ngôn ngữ, và Thẻ ứng viên xuất hiện sau khi lượt xử lý nền hoàn tất mà không làm ngắt quãng việc đọc.
- **AC-01.2 (Nhiều vật trong ảnh)**:
  - *Given* Ảnh chụp thực đơn có ba món nhận diện được và tùy chọn tự lưu (`F-25`) đang bật,
  - *When* Phản hồi hoàn tất,
  - *Then* giao diện hiển thị ba Thẻ ứng viên để người học chọn và không Thẻ nào được tự lưu.
- **AC-01.3 (Không gửi câu hỏi rỗng)**:
  - *Given* Người học giữ nút nói ở nơi ồn và ASR trả bản chép lời rỗng,
  - *When* người học thả nút,
  - *Then* không có Lượt hỏi nào được gửi tới mô hình và ứng dụng mời nói lại hoặc gõ phím.

---

### EPIC-02: Thẻ, Bộ sưu tập & Ôn tập (`Cards, Collection & Review`)

#### Mô tả nghiệp vụ
Biến Thẻ ứng viên thành Thẻ đã lưu trong Bộ sưu tập của Track đang học, quản lý vòng đời Thẻ (tạo tay, sửa, gộp, xóa, phân nhóm theo Chuyến đi và Chủ đề) và vận hành một lịch lặp lại ngắt quãng duy nhất cho mỗi Thẻ, cập nhật đồng nhất từ mọi nguồn Lượt nhớ.

#### User Stories tiêu biểu
- **US-02.1**: Là một `LEARNER`, tôi muốn lưu thẻ bằng một chạm và ôn lại hôm sau bằng chính ảnh mình đã chụp để nhớ từ gắn với ngữ cảnh thật.
- **US-02.2**: Là một `LEARNER` đi du lịch, tôi muốn bật một Chuyến đi *"Tokyo 12/2026"* để mọi thẻ mới tự gắn vào và ôn riêng theo chuyến đi đó.
- **US-02.3**: Là một `LEARNER` học cả tiếng Anh và tiếng Nhật, tôi muốn Bộ sưu tập, lịch ôn và tiến độ của mỗi Track tách biệt nhau.

#### Yêu cầu chi tiết
1. **Quy tắc định danh Thẻ & Ảnh**:
   - Một Thẻ là một Từ đã chuẩn hóa (`canonical_term`: chữ thường, bỏ mạo từ `a/an/the`) kèm `part_of_speech` và một Nghĩa (`Sense`), thuộc đúng một Track. Mức thuộc và lịch ôn gắn với Thẻ.
   - Một Phản hồi cho ra không, một hoặc nhiều Thẻ ứng viên; Thẻ ứng viên chỉ thành Thẻ khi được lưu.
   - `ManualCard` dùng được cho học tập và Moment trực tiếp, nhưng không được đăng Moment công khai lên Discover (`F-86`). Độ khó (`A1`–`C2`) do mô hình ước lượng, người học sửa được.
   - Mỗi Ảnh chụp được nén cục bộ về cạnh dài tối đa `1080 px` (WebP/JPEG ~`100–200 KB`) và xóa EXIF vị trí ngay khi lưu. Ảnh mới nhất làm ảnh bìa mặc định trên Bộ sưu tập (người học đổi ảnh bìa được); màn Ôn tập và Minigame tự xoay vòng giữa các Ảnh của Thẻ.
   - Trong `v1.0`, `Learner` dùng ngôn ngữ mẹ đẻ `vi` và có thể tạo nhiều Track; mỗi lúc chỉ một Track đang học.
2. **Lưu, quản lý Thẻ & Lịch ôn tập**:
   - **F-21** `P0` — Hiển thị Thẻ ứng viên sau mỗi Phản hồi (không, một hoặc nhiều; `EC-02`, `EC-03`) gồm Từ, phiên âm, Nghĩa, ví dụ, Ảnh và nút nghe.
   - **F-22** `P0` — Lưu Thẻ vào Bộ sưu tập cục bộ bằng một chạm (nén ảnh `<= 1080 px` và xóa EXIF ngay trên thiết bị); cho phép sửa, **"Đổi ảnh"** ngay tại Chi tiết Thẻ (chỉnh ảnh hiện tại / chọn Thư viện / chụp mới, cắt tròn hoặc **`"Tách nhãn dán vật thể"`** `ObjectSticker` đồng nhất Android & iOS qua `addPhotoToCard(..., setAsCover = true)`, `ADR-0013`), xóa và tạo Thẻ tạo tay (`ManualCard`).
   - **F-23** `P0` — Ôn tập bằng thuật toán **FSRS-5** (cài thuần Kotlin trong KMP `shared`), một lịch lặp lại ngắt quãng duy nhất cho mỗi Thẻ, xoay vòng các Ảnh của Thẻ làm gợi ý (hiện ảnh trước, người học nói hoặc chọn nghĩa rồi nghe đáp án). Quy tắc cập nhật thống nhất từ 3 nguồn `Recall`:
     - Chỉ **giãn khoảng cách khi Thẻ đã đến hạn** (tối đa 1 lần giãn mỗi ngày địa phương; luyện trước hạn vẫn ghi `Recall` cho `Streak`/tiến độ nhưng không nhân khoảng cách).
     - Trọng số nguồn: `REVIEW = 1,0×`; `MINIGAME` chọn/ghép thụ động `= 0,7×`; `PRONUNCIATION` đạt `Tốt`/`Gần đúng` `= 0,5×` và **bị chặn trần dưới ngưỡng `MASTERED` (tối đa 20 ngày)**.
     - Khi quên Thẻ đang ở `MASTERED`: hạ về `LEARNING` theo mức phục hồi mềm `max(1 ngày, floor(0,25 × interval cũ))`, tối đa `7 ngày`. Áp dụng giới hạn số thẻ mỗi ngày và ưu tiên thẻ sắp quên (`EC-15`).
   - **F-24** `P1` — Nhóm Thẻ theo Chuyến đi (`Trip` có tên và ngày; khi đang bật thì Thẻ mới tự gắn vào) hoặc Chủ đề (`Topic` do mô hình gán, người học sửa được); không nhóm theo tọa độ GPS để tránh lưu dữ liệu vị trí.
   - **F-25** `P1` — Tùy chọn tự lưu Thẻ (tắt mặc định); chỉ tự lưu khi Phản hồi có đúng một Thẻ ứng viên và không có xung đột trùng `canonical_term`.
   - **F-26** `P2` — Xuất Thẻ ra định dạng CSV hoặc tệp nhập được vào Anki.
3. **Ngoại lệ EPIC-02**:
   - **EC-10** `P0` — Lượt xử lý nền (`F-10`) thất bại hoặc trả dữ liệu sai lược đồ: lưu dưới dạng `Thẻ chưa đầy đủ`; tự thử lại; cho sửa tay; tính vào số thẻ đã lưu nhưng loại khỏi ôn tập, minigame và Moments cho đến khi đầy đủ.
   - **EC-11** `P0` — Chụp trùng một Từ trong cùng Track: so khớp bằng `canonical_term` + `part_of_speech`; chỉ tự gộp không hỏi khi khớp hoàn toàn `canonical_term` và `sense` đã chuẩn hóa; nếu trùng `canonical_term` nhưng AI diễn đạt `sense` khác thì hiển thị xác nhận 1 chạm (*"Thêm ảnh vào thẻ có sẵn"* hoặc *"Tạo thẻ nghĩa mới"*). Khi gộp thì lưu thêm Ảnh mới và không nhân đôi lịch ôn.
   - **EC-12** `P1` — Từ có nhiều nghĩa hoặc nhiều loại từ: cho chọn nghĩa khớp ảnh; nghĩa khác tạo Thẻ riêng.
   - **EC-13** `P1` — Sửa Từ hoặc Nghĩa trên Thẻ đã học: giữ lịch sử học và hỏi người học có muốn đặt lại Mức thuộc không; nếu sau khi sửa trùng với Thẻ sẵn có thì đề nghị gộp, giữ mọi Ảnh và lịch ôn tốt hơn. Sửa trường khác (ví dụ, Chủ đề, Chuyến đi) không đổi Mức thuộc.
   - **EC-14** `P0` — Đổi Track giữa chừng: Thẻ giữ nguyên Track ban đầu; ôn tập và tiến độ tách theo Track.
   - **EC-15** `P1` — Quay lại sau thời gian dài làm thẻ đến hạn dồn lại: giới hạn số thẻ mỗi ngày, ưu tiên thẻ sắp quên, không trình bày như khoản nợ.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-02.1 (Gộp Thẻ khi chụp trùng)**:
  - *Given* Track Việt–Anh đã có Thẻ `"cup"` nghĩa `"cái cốc"` đến hạn ôn sau 4 ngày,
  - *When* người học chụp chiếc cốc khác và lưu Thẻ ứng viên `"cup"` cùng Nghĩa,
  - *Then* Bộ sưu tập vẫn chỉ có một Thẻ `"cup"` với hai Ảnh và giữ nguyên hạn ôn sau 4 ngày.
- **AC-02.2 (Thẻ chưa đầy đủ không vào ôn tập)**:
  - *Given* Lượt xử lý nền cho Thẻ `"menu"` thất bại và người học vẫn bấm lưu,
  - *When* người học mở phiên ôn tập hoặc minigame,
  - *Then* Thẻ `"menu"` không xuất hiện và không sinh Lượt nhớ, nhưng vẫn đếm trong "số thẻ đã lưu" và gắn nhãn "chưa đầy đủ" trong Bộ sưu tập.
- **AC-02.3 (Gộp khi sửa trùng)**:
  - *Given* Bộ sưu tập có Thẻ `"mug"` (2 Ảnh, `LEARNING`) và Thẻ `"cup"` (1 Ảnh, `MASTERED`) cùng Nghĩa `"cái cốc"`,
  - *When* người học sửa Từ của `"mug"` thành `"cup"` và đồng ý gộp,
  - *Then* còn lại một Thẻ `"cup"` với 3 Ảnh và giữ lịch ôn của Thẻ `MASTERED`.

---

### EPIC-03: Quản lý Mô hình, Chế độ Xử lý Lai & Vận hành Cloud (`Model Packs, Hybrid Processing & Cloud Ops`)

#### Mô tả nghiệp vụ
Đánh giá phần cứng thiết bị, đề xuất Chế độ xử lý theo Nhóm thiết bị, quản lý vòng đời gói mô hình kèm Bản demo lúc tải gói, vận hành Chế độ Cloud tùy chọn có đồng ý rõ ràng và cung cấp công cụ cấu hình vận hành Cloud cho `ADMIN`. Giao diện và dữ liệu học không phụ thuộc chế độ đã tạo ra chúng (kiến trúc ở mục 7.4).

#### User Stories tiêu biểu
- **US-03.1**: Là một `LEARNER` dùng máy RAM 4 GB, tôi muốn ứng dụng thông báo rõ máy không đủ cấu hình chạy offline và đề xuất Chế độ Cloud kèm giải thích dữ liệu nào rời máy, thay vì bị treo ứng dụng.
- **US-03.2**: Là một `LEARNER` có máy mạnh, tôi muốn tải gói mô hình qua Wi-Fi, tạm dừng/tiếp tục khi rớt mạng và dùng thử Bản demo ngay trong lúc chờ.
- **US-03.3**: Là một `LEARNER` đang ở Chế độ Cloud mà mất mạng, tôi muốn vẫn chụp hỏi được để ứng dụng tự xử lý khi có mạng trở lại.
- **US-03.4**: Là một `ADMIN`, tôi muốn cập nhật hạn mức Cloud hằng ngày, phiên bản API tối thiểu và xem chi phí/độ trễ ẩn danh mà không phải phát hành lại ứng dụng.

#### Yêu cầu chi tiết
1. **Quản lý gói mô hình, bản demo và cài đặt**:
   - **F-27** `P0` — Màn hình tải và quản lý gói mô hình phân thành **3 lớp tách biệt** hiển thị dung lượng, tiến độ, tạm dừng, tiếp tục, kiểm tra checksum và xóa (ưu tiên Wi-Fi): (1) *Gói lõi Offline* (VLM đa ngôn ngữ + ASR tiếng Việt + TTS tiếng Việt + gói giọng Track đầu tiên), (2) *Gói ngôn ngữ đích tải theo nhu cầu* khi tạo Track Nhật/Hàn/Trung/Pháp, và (3) *Gói PAM tiếng Anh* tùy chọn (`F-68`).
   - **F-28** `P0` — Phát hiện cấu hình không đủ khả năng và hiển thị hướng dẫn rõ ràng thay vì treo máy; đề xuất Chế độ Cloud cho thiết bị không đủ cấu hình.
   - **F-29** `P0` — Quản lý Track: trong `v1.0` khóa `native_language = vi` (vẫn lưu cặp `(native_language, target_language)` trong DB), chọn/đổi 5 ngôn ngữ đích (`Anh`, `Nhật`, `Hàn`, `Trung`, `Pháp`) và Trình độ (`A1`–`C1`).
   - **F-30** `P1` — **Bản demo giới hạn ngoại tuyến**: đóng gói sẵn 5–10 Thẻ và mẫu hỏi đáp tĩnh trong ứng dụng để người học trải nghiệm nghe, xem thẻ và chơi thử minigame ngay trong lúc chờ tải gói mô hình (`F-27`) hoặc khi Bộ sưu tập còn ít thẻ (`EC-29`).
   - **F-31** `P1` — Tiết kiệm pin (`BatterySaver`): giảm độ phân giải ảnh chụp và chọn mô hình nhẹ hơn khi cần.
2. **Đánh giá thiết bị & đề xuất Chế độ xử lý**:
   - **F-32** `P0` — Đánh giá thiết bị khi mở lần đầu: RAM vật lý và bộ nhớ khả dụng cấp cho tiến trình ứng dụng (đặc biệt giới hạn Jetsam trên iOS), dung lượng lưu trữ trống, chip/NPU hoặc Apple Neural Engine, phiên bản hệ điều hành; chạy thử suy luận mẫu ngắn để đo độ trễ với máy trung gian.
   - **F-33** `P0` — Xếp Nhóm thiết bị và đề xuất Chế độ xử lý theo ngưỡng riêng cho từng hệ điều hành; người học luôn có quyền chọn cuối cùng (mọi nhóm đều được phép chọn Cloud nếu không muốn tải gói lớn). Các ngưỡng dưới đây là giả định ban đầu, chốt lại sau spike `M0`.

   | Nhóm | Điều kiện Android (đề xuất, chốt ở M0) | Điều kiện iOS (đề xuất, chốt ở M0) | Đề xuất cho người học |
   | :--- | :--- | :--- | :--- |
   | **A: máy mạnh** | RAM `>= 8 GB`, chip đời mới có NPU, đủ bộ nhớ trống | RAM `>= 8 GB` (hoặc hạn mức Jetsam đủ tải trọn gói mô hình), chip Apple Silicon đời mới, đủ bộ nhớ trống | Chế độ Offline: tải gói mô hình (~3 GB) |
   | **B: trung gian** | RAM `6 GB` đến dưới `8 GB`, hoặc không rõ cấu hình | RAM `6 GB` (cần đo thực tế giới hạn Jetsam trên từng dòng máy) | Chạy thử đo độ trễ và mức RAM (`F-32`); đạt đề xuất Offline, không đạt đề xuất Cloud |
   | **C: máy yếu** | RAM `< 6 GB` hoặc thiếu bộ nhớ trống | RAM `< 6 GB` (hoặc không đủ hạn mức Jetsam) hoặc thiếu bộ nhớ trống | Chế độ Cloud, kèm màn hình đồng ý (`F-34`) |

3. **Chế độ Cloud**:
   - **F-34** `P0` — Màn hình đồng ý rõ ràng trước lần đầu dùng Chế độ Cloud: giải thích ảnh và âm thanh gửi lên máy chủ (bao gồm việc gửi kèm lại ảnh phiên khi đặt câu hỏi nối tiếp theo `F-13`), chính sách xóa ngay sau từng lượt xử lý (`F-41`) và cách rút lại đồng ý trong cài đặt.
   - **F-35** `P0` — Gửi yêu cầu qua REST API multipart (ảnh, âm thanh hoặc câu hỏi dạng chữ, ngữ cảnh phiên ngắn hạn nếu có, cặp ngôn ngữ, Trình độ) và nhận Phản hồi theo cùng lược đồ của Chế độ Offline (`F-08`, `F-10`).
   - **F-36** `P0` — Nén ảnh, cắt khoảng lặng âm thanh và xóa EXIF ngay trên thiết bị trước khi gửi; áp giới hạn kích thước mỗi yêu cầu.
   - **F-37** `P1` — Biểu tượng nhỏ trên màn hình camera luôn cho biết đang ở chế độ `Offline` hay `Cloud`.
   - **F-38** `P0` — Chuyển đổi giữa hai chế độ trong cài đặt bất kỳ lúc nào; Bộ sưu tập và lịch ôn dùng chung.
   - **F-39** `P0` — Mất mạng hoặc máy chủ lỗi ở Chế độ Cloud: lưu vào hàng đợi `Lượt hỏi chờ xử lý` ("chụp trước, xử lý sau") với giới hạn tối đa **`10 lượt chờ`** và thời hạn **`7 ngày`** (cho phép xem/xóa bớt trước khi gửi; trừ vào hạn mức của ngày thực tế xử lý); vẫn cho tạo Thẻ tạo tay, thông báo trạng thái rõ và gợi ý tải gói Offline nếu máy đủ cấu hình.
   - **F-40** `P1` — Không bao giờ yêu cầu Tài khoản: định danh bằng `X-Device-Id` ẩn danh kết hợp bắt buộc **App Attestation** (Play Integrity API trên Android / App Attest trên iOS) và rate-limit IP/subnet (`QĐ-05`). Hạn mức khởi điểm mặc định (cấu hình động bởi `ADMIN` qua `F-42`): **`20 lượt hỏi/ngày`** (`+10 lượt` ngày đầu làm quen) và **`30 lượt Đọc thử/ngày`** mỗi thiết bị. Khi chạm hạn mức, thông báo rõ và gợi ý chuyển Offline hoặc chờ chu kỳ tiếp theo (chính sách thương mại xem Câu hỏi mở #3).
   - **F-41** `P0` — Máy chủ Cloud hoàn toàn stateless, xóa ảnh và âm thanh ngay sau từng lượt xử lý, không có ngoại lệ lưu tạm để gỡ lỗi; chỉ lưu số liệu kỹ thuật ẩn danh (độ trễ, mã lỗi, phiên bản mô hình, chi phí ước tính). Gỡ lỗi dựa trên số liệu ẩn danh và báo cáo tự nguyện có đồng ý đính kèm dữ liệu (`F-15`, `F-70`).
4. **Vận hành Cloud cho `ADMIN`**:
   - **F-42** `P1` — Web Admin nội bộ tối giản (khóa sau SSO/VPN, chung hệ sinh thái TypeScript backend) và API quản trị cho `ADMIN` cấu hình động hạn mức Cloud hằng ngày, phiên bản API tối thiểu, ngưỡng phân loại `DeviceTier`, manifest phiên bản gói mô hình, và xem bảng số liệu kỹ thuật ẩn danh (độ trễ, tỷ lệ lỗi, chi phí mỗi lượt).
5. **Ngoại lệ EPIC-03**:
   - **EC-16** `P0` — Mất mạng hoặc hết dung lượng khi đang tải gói: tiếp tục từ đoạn dang dở; báo rõ dung lượng cần thêm; không để gói ở trạng thái nửa vời.
   - **EC-17** `P0` — Tệp mô hình hỏng hoặc sai phiên bản: kiểm tra checksum sau tải; tự tải lại tệp lỗi; cho xóa và tải lại tại `F-27`.
   - **EC-18** `P0` — Hệ điều hành đóng ứng dụng do thiếu bộ nhớ khi đang suy luận: mở lại không mất Thẻ đã lưu; khôi phục phiên hoặc mời chụp lại; ghi nhận sự cố để hạ cấu hình mô hình.
   - **EC-19** `P1` — Máy nóng hoặc pin dưới 15%: giảm tải theo `F-31`; gợi ý tạm chuyển sang Cloud nếu người học đã đồng ý Cloud trước đó.
   - **EC-20** `P1` — Xóa gói mô hình khi còn Thẻ đang xử lý nền: cảnh báo trước; chuyển tác vụ sang hàng đợi để chạy lại khi gói được tải lại.
   - **EC-21** `P0` — Máy chủ Cloud quá tải, hết thời gian chờ hoặc lỗi 5xx: thử lại có giới hạn (backoff); đưa vào hàng đợi (`F-39`); thông báo thời gian chờ ước tính; không treo giao diện.
   - **EC-22** `P1` — Mạng di động trả phí hoặc yếu: cảnh báo dung lượng gửi đi; cho chọn "chỉ gửi qua Wi-Fi"; nén tối đa trước khi gửi (`F-36`).
   - **EC-23** `P0` — Ứng dụng cũ không tương thích phiên bản API: API có versioning; ứng dụng cũ nhận mã lỗi chuẩn kèm hướng dẫn cập nhật.
   - **EC-24** `P1` — Đánh giá thiết bị sai: cho đổi chế độ thủ công (`F-38`); nếu độ trễ Offline vượt ngưỡng nhiều lần liên tiếp thì gợi ý chuyển sang Cloud.
   - **EC-25** `P0` — Gửi hàng loạt hoặc chạm hạn mức ngày: giới hạn tần suất và hạn mức theo `X-Device-Id`; thông báo rõ và gợi ý học Offline.
   - **EC-26** `P1` — Ảnh hoặc âm thanh gửi lên Cloud chứa nội dung vi phạm: lọc đầu vào ở máy chủ, từ chối xử lý, trả thông báo và xóa ngay.
   - **EC-27** `P1` — Rút lại đồng ý Cloud khi còn yêu cầu đang chạy: dừng gửi yêu cầu mới ngay; gọi API hủy yêu cầu đang chạy hoặc hủy kết quả; máy chủ xác nhận không còn dữ liệu của yêu cầu đó.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-03.1 (Không gửi dữ liệu trước khi đồng ý)**:
  - *Given* Thiết bị Nhóm C mới cài đặt, người học chưa từng đồng ý Chế độ Cloud,
  - *When* người học chọn Chế độ Cloud tại màn thiết lập,
  - *Then* màn đồng ý `F-34` hiển thị trước và không có yêu cầu mạng nào chứa ảnh hay âm thanh được gửi đi cho đến khi người học bấm đồng ý.
- **AC-03.2 (Chụp trước, xử lý sau)**:
  - *Given* Người học đang ở Chế độ Cloud và thiết bị mất mạng,
  - *When* người học chụp hỏi ba lần liên tiếp rồi kết nối mạng lại,
  - *Then* ba Lượt hỏi chờ xử lý được lưu cục bộ, hiển thị trong hàng đợi và tự động gửi tuần tự khi có mạng; mỗi Lượt hỏi chỉ được xử lý đúng một lần (nhờ `Idempotency-Key`).
- **AC-03.3 (Tiếp tục tải gói mô hình)**:
  - *Given* Gói mô hình 3 GB đã tải được 1,2 GB thì mất mạng,
  - *When* có Wi-Fi trở lại,
  - *Then* việc tải tiếp tục từ 1,2 GB và gói chỉ được kích hoạt sau khi vượt qua kiểm tra checksum.

---

### EPIC-04: Trang Tiến độ Học (`Learning Progress`)

#### Mô tả nghiệp vụ
Giúp người học thấy rõ thành quả và duy trì thói quen học mỗi ngày. Toàn bộ số liệu tính cục bộ từ Bộ sưu tập và bảng `recalls`, nên chạy được khi tắt mạng. Số liệu đếm theo Thẻ (*"100 từ đã thuộc"* nghĩa là 100 Thẻ ở Mức thuộc `MASTERED`; giao diện vẫn gọi tự nhiên là "từ"). Tiến độ tách theo Track, riêng `Chuỗi ngày học` tính chung cho Người học.

#### User Stories tiêu biểu
- **US-04.1**: Là một `LEARNER`, tôi muốn thấy số từ mới, số từ đã thuộc và chuỗi ngày học để giữ động lực quay lại mỗi ngày.
- **US-04.2**: Là một `LEARNER` bận rộn, tôi muốn đặt mục tiêu 5 từ mới mỗi ngày và nhận nhắc học bằng thông báo cục bộ.

#### Yêu cầu chi tiết
1. **Số liệu & Mức thuộc**:
   - **F-43** `P0` — Màn hình tiến độ: số từ mới, số thẻ đã lưu, số lượt hỏi và thời gian học theo ngày, tuần, tháng; hoạt động hoàn toàn offline.
   - **F-44** `P0` — Chuỗi ngày học (`Streak`) và lịch hoạt động dạng bản đồ nhiệt (một chuỗi cho mỗi người học trên mọi Track). Ngày học là ngày có ít nhất một Lượt nhớ hoặc một Thẻ được lưu; hỏi mà không lưu không tính.
   - **F-45** `P0` — Mức thuộc (`Mastery`) của từng Thẻ: `NEW` (chưa có Lượt nhớ nào), `MASTERED` (`interval >= 21 ngày` **và** có ít nhất một Lượt nhớ đạt từ nguồn `REVIEW` hoặc `MINIGAME`), còn lại là `LEARNING`; cập nhật từ lịch ôn thống nhất (`F-23`).
2. **Động lực & gợi ý**:
   - **F-46** `P1` — Mục tiêu hằng ngày dẫn xuất trực tiếp từ cấu hình bền vững `dailyGoalMinutes` (`5 / 10 / 15 / 20 phút/ngày`, `ADR-0012`) kèm nhắc học bằng thông báo cục bộ.
   - **F-47** `P1` — Huy hiệu và 4 cột mốc cá nhân tự nâng bậc động theo `Track.level` (`A1: 100`, `A2: 350`, `B1: 800`, `B2: 1600`, `C1: 3000` thẻ mục tiêu, tự chuyển bậc cao hơn khi vượt mốc để không bao giờ tràn tỷ số như `25/10`); không có bảng xếp hạng hay so sánh với người khác (`ADR-0012`).
   - **F-48** `P1` — Phân bố Thẻ theo Chủ đề và Chuyến đi, chỉ ra chủ đề còn yếu để gợi ý ôn nhanh.
   - **F-49** `P2` — Đóng băng chuỗi (`Streak Freeze`), giúp một ngày bận không làm mất cả chuỗi.
   - **F-50** `P1` — **Tiến trình XP (`XpProgress`, `ADR-0012`)**: lưu bền vững tổng điểm XP tích lũy trên thiết bị (`learner_profile.total_xp` qua migration `5.sqm`; `+15 XP` khi lưu Thẻ, `+10 XP` mỗi Lượt nhớ đạt hoặc câu trả lời/thưởng Minigame), hiển thị thanh tiến trình cấp độ **`Cấp L`** (cần `100 × L` XP mỗi cấp) tách bạch hoàn toàn với Trình độ CEFR mục tiêu `Track.level` (`A1`–`C1`), thay thế nhãn ước lượng `Pre-A1 – A1` gây mâu thuẫn trước đây.
   - **F-51** `P2` — Báo cáo tuần dạng ảnh chia sẻ được, chỉ chứa số liệu, không chứa Ảnh gốc của người học.
3. **Ngoại lệ EPIC-04**:
   - **EC-28** `P1` — **Đổi múi giờ khi đi du lịch hoặc chỉnh đồng hồ thiết bị**: Ngày học ghi theo ngày địa phương tại thời điểm hoàn thành; nếu chuyển múi giờ khiến hai ngày học liên tiếp cách nhau không quá 36 giờ thực tế thì vẫn giữ nguyên `Streak` (không cắt chuỗi oan); nếu đồng hồ thiết bị bị chỉnh lùi về quá khứ, không ghi đè ngày đã hoàn thành và bỏ qua mốc thời gian bất hợp lệ.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-04.1 (Ngày học chỉ tính khi có học thật)**:
  - *Given* Chuỗi ngày học đang là 6 ngày,
  - *When* trong ngày thứ 7 người học chỉ hỏi ba lượt nhưng không lưu Thẻ nào và không ôn tập,
  - *Then* ngày thứ 7 không được tính là Ngày học và chuỗi không tăng lên 7.
- **AC-04.2 (Mức thuộc theo khoảng cách ôn)**:
  - *Given* Thẻ `"ticket"` đang ở `LEARNING` với khoảng cách ôn 12 ngày,
  - *When* người học nhớ đúng ở lần ôn tiếp theo và khoảng cách mới tính ra 25 ngày,
  - *Then* Thẻ chuyển sang `MASTERED` và số "từ đã thuộc" của Track tăng thêm 1.
- **AC-04.3 (Giữ chuỗi khi đổi múi giờ du lịch)**:
  - *Given* Người học hoàn thành Ngày học lúc 22:00 tại Việt Nam (UTC+7) rồi bay sang Nhật Bản (UTC+9) hoặc châu Âu (UTC+1),
  - *When* người học hoàn thành hoạt động tiếp theo sau 26 giờ thực tế (tương ứng ngày địa phương kế tiếp hoặc lệch múi giờ),
  - *Then* `Streak` không bị đặt lại về 0.

---

### EPIC-05: Minigame (`Minigames`)

#### Mô tả nghiệp vụ
Biến việc ôn từ thành ván chơi ngắn 1–3 phút dùng chính Thẻ và Ảnh thật của người học, giúp trí nhớ gắn với bối cảnh thật.

#### User Stories tiêu biểu
- **US-05.1**: Là một `LEARNER`, tôi muốn chơi một ván ghép ảnh và từ trong 2 phút lúc chờ xe buýt và kết quả được tính như một buổi ôn tập.
- **US-05.2**: Là một `LEARNER`, tôi muốn tắt các loại minigame mình không thích và tắt âm thanh hiệu ứng.

#### Yêu cầu chi tiết
1. **Danh mục minigame**:
   - **F-52** `P0` — **Ghép ảnh và từ**: kéo từ vào đúng ảnh trong lưới 4 đến 6 thẻ.
   - **F-53** `P0` — **Nghe và chọn**: máy đọc một từ, người chơi chạm vào ảnh đúng trong bốn ảnh.
   - **F-54** `P0` — **Nói đúng từ**: hiện ảnh, người chơi nói từ bằng ngôn ngữ đích; PAM (EPIC-06) chấm với tiếng Anh; khi PAM chưa khả dụng hoặc với ngôn ngữ đích khác thì dùng `WordCheck` qua ASR LiteRT hoặc ASR offline của OS (nhận đúng từ tính là một Lượt nhớ đạt). Nếu ngôn ngữ đích chưa có ASR offline đạt chuẩn ở Chế độ Offline thì tạm ẩn trò này kèm giải thích ngắn.
   - **F-55** `P1` — **Lật thẻ trí nhớ**: lật cặp ảnh và từ trùng nhau, có đếm giờ.
   - **F-56** `P1` — **Xếp chữ**: sắp lại chữ cái bị xáo trộn thành từ với ảnh làm gợi ý.
   - **F-57** `P1` — **Điền vào chỗ trống**: điền từ còn thiếu trong câu ví dụ của Thẻ.
   - **F-58** `P1` — **Săn đồ vật**: đề bài như *"tìm thứ gì màu đỏ"* hoặc *"tìm một cái cốc"*, người chơi hướng camera vào vật thật để mô hình xác nhận và đọc tên. Ở Chế độ Cloud, mỗi lần chụp xác nhận tính là 1 lượt Cloud Ask; màn vào ván hiển thị rõ số lượt Cloud còn lại trong ngày và khóa vào ván khi đã chạm hạn mức (`F-40`).
   - **F-59** `P2` — **Đua tốc độ**: trả lời liên tiếp trong 60 giây, càng nhanh và liên tục càng nhiều điểm.
   - **F-60** `P2` — **Thử thách hằng ngày**: bộ 5 câu trộn nhiều dạng sinh từ Thẻ của người chơi, gồm cả Thẻ lưu từ Moments.
2. **Quy tắc chung**:
   - Mỗi câu trả lời có chấm trong ván là một Lượt nhớ (`MINIGAME`), cập nhật chung lịch ôn (`F-23`), Mức thuộc (`F-45`) và trang tiến độ.
   - Chạy offline hoàn toàn (trừ `F-58` dùng `Engine` theo chế độ hiện tại); các ván không cần mô hình lớn thì không gọi mô hình lớn để tiết kiệm pin.
   - Độ khó thích ứng: thẻ hay sai xuất hiện nhiều hơn, thẻ đã thuộc thưa dần, đối chiếu Độ khó của Thẻ với Trình độ của Track.
   - Điểm thưởng hằng ngày có giới hạn để tránh thiết kế gây nghiện; không có bảng xếp hạng.
   - Cho phép tắt từng loại minigame và tắt âm thanh hiệu ứng trong cài đặt.
   - Thẻ lưu từ Moments (`F-75`) xuất hiện như mọi Thẻ khác; Thẻ chưa đầy đủ bị loại ra.
3. **Ngoại lệ EPIC-05**:
   - **EC-29** `P0` — Bộ sưu tập có dưới 4 Thẻ đầy đủ hoặc thẻ thiếu ảnh/âm thanh: thông báo cần thêm thẻ; ẩn trò không đủ dữ liệu; mời chơi thử bằng thẻ mẫu của Bản demo (`F-30`).

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-05.1 (Minigame cập nhật cùng lịch ôn)**:
  - *Given* Thẻ `"bottle"` đến hạn ôn hôm nay,
  - *When* người học chọn đúng `"bottle"` trong ván Nghe và chọn (`F-53`),
  - *Then* một Lượt nhớ đạt nguồn `MINIGAME` được ghi nhận, lịch ôn của `"bottle"` giãn ra và Thẻ không còn đến hạn trong phiên ôn hôm nay.
- **AC-05.2 (Ẩn trò không đủ dữ liệu)**:
  - *Given* Track đang học chỉ có 3 Thẻ đầy đủ,
  - *When* người học mở `Học tập → Trò chơi`,
  - *Then* các trò yêu cầu từ 4 thẻ trở lên bị ẩn kèm thông báo cần thêm thẻ và có nút chơi thử bằng thẻ mẫu.

---

### EPIC-06: Chấm điểm Phát âm (`Pronunciation Assessment`)

#### Mô tả nghiệp vụ
Mô-đun chấm phát âm (**PAM**) tách hoàn toàn khỏi ASR. ASR cố đoán từ hợp lý nhất ngay cả khi người nói phát âm lệch, nên điểm tin cậy của ASR không đo được độ chuẩn phát âm. PAM biết trước Từ tham chiếu, so khớp âm vị nghe được với âm vị kỳ vọng và chỉ rõ âm cần sửa. Trong `v1.0`, ngôn ngữ hiệu chỉnh đầu tiên là **tiếng Anh cho người học tiếng Việt** (kiến trúc ở mục 7.5; phương án kỹ thuật & dữ liệu hiệu chỉnh ở Phụ lục B).

#### User Stories tiêu biểu
- **US-06.1**: Là một `LEARNER`, tôi muốn bấm *"Đọc thử"* trên thẻ `"three"`, đọc to và biết âm `/θ/` của mình chưa chuẩn kèm nút nghe mẫu và nghe lại giọng của mình.
- **US-06.2**: Là một `LEARNER`, tôi muốn kết quả chấm phát âm không bao giờ làm tôi tụt tiến độ để tôi thoải mái luyện nói.

#### Yêu cầu chi tiết
1. **Chấm điểm & phản hồi**:
   - **F-61** `P0` — PAM tách rời ASR: đầu vào là âm thanh người học đọc và Từ tham chiếu trên Thẻ; không dùng bản chép lời hay điểm tin cậy ASR làm điểm phát âm.
   - **F-62** `P0` — Lược đồ đầu ra dùng chung cho cả Offline và Cloud: điểm tổng (`overall`, lưu nội bộ), Mức phát âm (`band`), điểm từng từ, từng âm vị (kỳ vọng vs nghe được), loại lỗi (`omission` / `substitution` / `insertion`), độ tin cậy và phiên bản mô hình chấm (mục 7.5).
   - **F-63** `P0` — Phản hồi hiển thị theo Mức phát âm (`Tốt`, `Gần đúng`, `Cần luyện`) kèm tô màu âm vị cần sửa, nút nghe mẫu và nghe lại bản thu; không hiển thị điểm số thô trong `v1.0`.
   - **F-64** `P0` — Hiệu chỉnh trọng số và ngưỡng trên bộ dữ liệu người học tiếng Việt (mỗi mẫu ít nhất 2 người chấm); chưa đạt tiêu chí nhận (mục 7.5) thì không bật phản hồi phát âm.
   - **F-65** `P0` — Chỉ bật chấm điểm cho ngôn ngữ đã hiệu chỉnh (tiếng Anh trong `v1.0`); các ngôn ngữ đích khác chỉ có nghe mẫu và nhắc lại.
   - **F-66** `P0` — Âm thanh thu để chấm chỉ giữ trên bộ nhớ tạm và xóa ngay sau khi chấm xong, trừ khi người học chủ động lưu để nghe lại; ở Chế độ Cloud áp dụng `F-41`.
   - **F-67** `P1` — Chấp nhận nhiều biến thể phát âm hợp lệ (giọng Anh, giọng Mỹ).
   - **F-68** `P1` — Gói mô hình PAM trên thiết bị là gói tải riêng, tùy chọn trong `F-27`. Ở Chế độ Offline giữ nguyên tắc thuần khiết 100% (không gọi lẻ PAM Cloud): nếu spike `M0` xác nhận bản lượng tử hóa đạt ngưỡng bộ nhớ/độ trễ khi chạy cùng VLM thì chạy PAM trên máy; ngược lại chỉ dùng `WordCheck` và không hiển thị Mức phát âm (người học muốn chấm PAM có thể chủ động đổi `ProcessingMode` sang `CLOUD`).
2. **Liên thông với Lượt nhớ & lịch sử**:
   - **F-69** `P1` — Lưu lịch sử kết quả phát âm theo từng từ để xem tiến bộ. Mức `Tốt` hoặc `Gần đúng` ghi một Lượt nhớ đạt (`PRONUNCIATION`, trọng số `0,5×` và chặn trần khoảng cách ở `<= 20 ngày` theo `F-23`); `Cần luyện` không ghi Lượt nhớ nào, nên phát âm không bao giờ làm Thẻ tụt Mức thuộc và không thể tự đẩy Thẻ lên `MASTERED`.
   - **F-70** `P2` — Nút *"Chấm chưa đúng"* để báo lỗi; chỉ gửi kèm đoạn âm thanh khi người học đồng ý rõ ràng.
3. **Ngoại lệ EPIC-06**:
   - **EC-30** `P0` — Âm thanh quá ngắn, quá dài, bị méo hoặc chỉ có tiếng ồn: không chấm; yêu cầu thu lại kèm lý do cụ thể.
   - **EC-31** `P0` — Đọc sang từ khác hẳn hoặc bỏ sót từ: báo *"chưa nhận ra đúng từ"* tách biệt với *"phát âm chưa chuẩn"*; không hiển thị điểm âm vị gây hiểu nhầm. *(Trường hợp lệch một âm vị trong cặp tối thiểu vẫn chấm ở mức âm vị để chỉ ra âm sai.)*
   - **EC-32** `P0` — Từ có nhiều cách đọc, tên riêng, từ mượn hoặc ngoài từ điển phát âm: chấp nhận biến thể (`F-67`); không có phiên âm tham chiếu thì gắn cờ độ tin cậy thấp hoặc không chấm.
   - **EC-33** `P0` — Giọng vùng miền, giọng trẻ em hoặc người học có tiếng mẹ đẻ khác tiếng Việt: hạ độ tin cậy, dùng nhận xét mềm hơn; không chặn Thẻ khỏi `MASTERED`.
   - **EC-34** `P1` — Cùng một cách đọc nhận kết quả khác nhau giữa các lần hoặc giữa Offline và Cloud: hiển thị theo Mức thay vì số thô; lưu phiên bản mô hình chấm; đo độ lệch bằng bộ kiểm thử trên cả hai chế độ.
   - **EC-35** `P0` — Ngôn ngữ đích chưa hiệu chỉnh (Nhật, Hàn, Trung, Pháp hoặc tiếng Việt): ẩn nút chấm (`F-65`); chỉ nghe mẫu và nhắc lại.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-06.1 (Phát âm không làm tụt tiến độ)**:
  - *Given* Thẻ `"three"` đang ở `MASTERED` với khoảng cách ôn 30 ngày,
  - *When* người học Đọc thử và nhận Mức `"Cần luyện"`,
  - *Then* không có Lượt nhớ nào được ghi, Thẻ giữ nguyên `MASTERED` và lịch ôn không đổi; kết quả vẫn lưu vào lịch sử phát âm của từ.
- **AC-06.2 (Tách "sai từ" khỏi "sai âm")**:
  - *Given* Thẻ tham chiếu là `"ship"`,
  - *When* người học đọc rõ ràng một từ khác hẳn là `"boat"`,
  - *Then* kết quả báo *"chưa nhận ra đúng từ"*, không hiển thị Mức phát âm hay tô màu âm vị. *(Ngược lại, nếu người học đọc lệch nguyên âm `/ɪ/` thành `/iː/`, hệ thống chấm ở mức âm vị và chỉ ra âm `/ɪ/` cần luyện.)*
- **AC-06.3 (Ẩn chấm điểm với ngôn ngữ chưa hiệu chỉnh)**:
  - *Given* Track đang học là Việt–Nhật,
  - *When* người học mở một Thẻ,
  - *Then* nút *"Đọc thử"* có chấm điểm bị ẩn; chỉ còn nút nghe mẫu và nhắc lại.

---

### EPIC-07: Moments Trực tiếp, Vòng Bạn bè & An toàn (`Direct Moments, Circle & Safety`)

#### Mô tả nghiệp vụ
**Moments** là lớp xã hội tùy chọn (chỉ yêu cầu Tài khoản khi bật Moments ở bản Wave 2 theo `QĐ-02`, `ADR-0012` và kết nối mạng, tách biệt hoàn toàn với lõi offline) cho phép gửi Thẻ trực tiếp đến widget màn hình chính của bạn bè trong Vòng bạn bè như Locket. Mỗi Moment luôn mang nội dung học (Từ, Nghĩa, phát âm, Ảnh), không chỉ là ảnh thuần túy.

#### User Stories tiêu biểu
- **US-07.1**: Là một `ACCOUNT_LEARNER`, tôi muốn bấm *"Gửi bạn"* ngay trên thẻ vừa lưu để bạn thấy ảnh và từ mới trên widget màn hình chính.
- **US-07.2**: Là một `ACCOUNT_LEARNER` nhận được Moment, tôi muốn lưu thẻ đó về học bằng một chạm và giữ nó vĩnh viễn kể cả khi người gửi thu hồi.
- **US-07.3**: Là một `ACCOUNT_LEARNER`, tôi muốn mời bạn vào Vòng bạn bè qua liên kết/mã, và có thể chặn hoặc báo cáo khi gặp nội dung không phù hợp.
- **US-07.4**: Là một `MODERATOR`, tôi muốn xem hàng chờ báo cáo, ẩn Moment vi phạm và khóa Tài khoản tái phạm trong vòng 24 giờ.

#### Yêu cầu chi tiết
1. **Quy tắc Moment & Thiết bị**:
   - Moment là **bản chụp cố định** của Thẻ tại thời điểm gửi: Từ, Nghĩa và một Ảnh do người gửi chọn (mặc định Ảnh mới nhất); không kèm Mức thuộc và **không tải bản ghi giọng nói của người gửi**. Phát âm trên Moment luôn được tổng hợp bằng **TTS từ `Term` và `targetLanguage` trên thiết bị người nhận** (thiếu gói giọng xử lý theo `EC-09`). Sửa Thẻ sau khi gửi không đổi Moment; Thẻ chưa đầy đủ không gửi được.
   - Lưu một Moment tạo Thẻ độc lập cho người nhận (có Mức thuộc và lịch ôn riêng, ghi nguồn người gửi); nếu trùng Từ trong cùng Track thì xử lý gộp/tách nghĩa theo `EC-11`.
   - Khi người gửi thu hồi hoặc Moment hết hạn, Moment biến khỏi widget và lịch sử của người nhận, nhưng Thẻ đã lưu vẫn tồn tại độc lập.
   - Moment thuộc ngôn ngữ mà người nhận chưa có Track vẫn xem được; bấm Lưu sẽ đề nghị tạo Track cho ngôn ngữ đó trước.
   - Một `Account` có thể đăng nhập lại trên thiết bị mới (hoặc vài thiết bị cùng nhận push Moments): hệ thống khôi phục Vòng bạn bè và lịch sử Moments còn hiệu lực từ máy chủ, kèm thông báo một lần nêu rõ Bộ sưu tập thẻ là dữ liệu cục bộ theo từng máy (chưa đồng bộ E2EE ở `v1.0`).
2. **Tài khoản, Vòng bạn bè & gửi/nhận**:
   - **F-71** `P0` — Xác thực thống nhất một bước bằng **Email OTP, Sign in with Google hoặc Sign in with Apple** (không dùng SMS OTP ở `v1.0`, không tách tab đăng ký/đăng nhập, không yêu cầu nhập ngày sinh trong ứng dụng; `POST /api/moments/v1/sessions` tự động đăng nhập tài khoản hiện có hoặc tạo mới nguyên tử — `QĐ-02`, `ADR-0012`) chỉ khi người học bật Moments.
   - **F-72** `P0` — Gửi Moment trực tiếp: ảnh vuông, Từ và Nghĩa (phát âm đọc bằng TTS trên máy người nhận); chọn một hoặc nhiều bạn trong Vòng bạn bè (không tạo nhóm chat).
   - **F-73** `P0` — Nút *"Gửi bạn"* đặt cạnh nút lưu trên Thẻ vừa lưu để gửi nhanh trong một chạm.
   - **F-74** `P0` — **Widget màn hình chính** (Android App Widget và iOS WidgetKit) hiển thị Moment trực tiếp mới nhất từ bạn bè; chạm mở đầy đủ và nghe phát âm TTS; lưu bản sao cục bộ (`moments_cache`) để vẫn hiển thị khi mất mạng.
   - **F-75** `P0` — Lưu Moment nhận được: một chạm tạo Thẻ độc lập trong Bộ sưu tập, đưa vào lịch ôn và minigame, ghi nguồn người gửi (tên với Moment trực tiếp, tên hiển thị với Moment công khai).
   - **F-76** `P1` — Vòng bạn bè (`Circle`): quan hệ **bạn bè đối xứng hai chiều** (chấp nhận lời mời thì cả hai cùng vào Vòng của nhau và cùng chiếm `1/20` suất), chỉ tham gia qua lời mời (liên kết, mã hoặc danh bạ); giới hạn đề xuất 20 bạn, xác nhận khi beta.
   - **F-77** `P1` — Lịch sử Moments dạng lưới gồm Moment đã gửi (hiển thị cả trạng thái kiểm duyệt/từ chối nếu có) và đã nhận, đánh dấu rõ Moment đã được lưu; khôi phục từ máy chủ khi đăng nhập lại trên máy mới.
   - **F-78** `P1` — Moment trực tiếp có thời hạn hiển thị mặc định **`7 ngày`** (người gửi chọn được `24 giờ` / `7 ngày` / `30 ngày`) và có thể thu hồi bất kỳ lúc nào; media của Moment hết hạn/thu hồi bị xóa cứng khỏi Object Storage trong vòng `24 giờ`; Thẻ người nhận đã lưu không bị ảnh hưởng.
   - **F-79** `P1` — Báo lượt lưu cho người gửi: Moment trực tiếp cho biết ai đã lưu; Moment công khai chỉ hiện tổng số lượt lưu.
3. **An toàn, kiểm duyệt & vận hành `MODERATOR` (bắt buộc hoàn thiện trước khi mở Moments)**:
   - **F-80** `P0` — Phân tách phạm vi hiển thị nghiêm ngặt theo `QĐ-01`: Moment trực tiếp chỉ đến bạn đã chọn trong Vòng; người lạ không bao giờ đưa Moment lên widget.
   - **F-81** `P0` — Kiểm duyệt tự động ảnh và văn bản trước khi hiển thị. Ứng dụng phát hiện tự động khuôn mặt và biển số xe trên thiết bị để gợi ý làm mờ (kèm cọ che thủ công bổ sung) trước khi gửi trực tiếp, và bắt buộc làm mờ với Moment công khai (`F-91`).
   - **F-82** `P0` — Xóa toàn bộ dữ liệu EXIF/vị trí khỏi ảnh ngay trên thiết bị trước khi tải lên.
   - **F-83** `P0` — Người học báo cáo Moment/Tài khoản, chặn người dùng và ẩn Moment. Khi Moment bị từ chối kiểm duyệt hoặc ẩn, người gửi thấy trạng thái *"Không được duyệt"* kèm lý do khái quát; nếu vi phạm kiểm duyệt `>= 3 lần` trong `24 giờ` thì tự động tạm khóa quyền đăng công khai `24 giờ` và gắn cờ cho `MODERATOR`. Web Moderation nội bộ tối giản (SSO/VPN) cung cấp hàng chờ kiểm duyệt cho `MODERATOR` xem nội dung gắn cờ/báo cáo và ra quyết định (duyệt, ẩn Moment, cảnh cáo, khóa/mở Tài khoản vi phạm) kèm nhật ký kiểm toán.
   - **F-84** `P0` — *(Đã cập nhật bởi `ADR-0012`)* Gỡ bỏ cổng nhập ngày sinh/16+ trong ứng dụng (`004_moments_drop_age_gate.sql`); thay bằng tách phát hành fail-closed Wave 1 (`WORDWAY_ENABLE_MOMENTS=false`, không có tài khoản hay lớp xã hội) và Wave 2 (`WORDWAY_ENABLE_MOMENTS=true`, khai báo xếp hạng độ tuổi phi-trẻ-em 16+/17+ trên Google Play & App Store, không có tài khoản trẻ em, duy trì trọn vẹn báo cáo/chặn và kiểm duyệt UGC `F-80`–`F-83`).
   - **F-85** `P0` — Cho phép xóa Tài khoản và toàn bộ Moment đã gửi theo yêu cầu (xóa cứng media khỏi Object Storage trong `24 giờ`).
4. **Ngoại lệ EPIC-07**:
   - **EC-36** `P0` — **Gửi Moment khi mất mạng hoặc lỗi tải ảnh giữa chừng**: không phát hành Moment thiếu ảnh; giữ ở trạng thái chờ thử lại cục bộ và cho phép hủy hoặc gửi lại khi có mạng.
   - **EC-37** `P0` — **Người nhận chặn người gửi sau khi đã nhận Moment**: gỡ ngay mọi Moment của người bị chặn khỏi widget và lịch sử; ngăn gửi mới và tự động gỡ quan hệ bạn bè đối xứng ở cả hai phía; Thẻ đã lưu trước đó vẫn giữ nguyên nhưng ẩn tên người gửi.
   - **EC-38** `P0` — **Người gửi xóa Tài khoản hoặc bị `MODERATOR` khóa**: thu hồi mọi Moment đã gửi khỏi widget, lịch sử và Discover (xóa cứng media trong `24 giờ`); Thẻ người khác đã lưu không bị xóa và đổi nguồn hiển thị thành ẩn danh.
   - **EC-39** `P1` — **Widget bị hệ điều hành (OEM Android hoặc hạn mức WidgetKit iOS) trì hoãn cập nhật nền**: cập nhật qua thông báo đẩy phù hợp chính sách nền tảng, giữ bản sao `moments_cache` khi chưa làm mới kịp, và cung cấp hướng dẫn tối ưu pin cho widget trong cài đặt.
   - **EC-40** `P1` — **Vòng bạn bè đạt giới hạn tối đa hoặc hủy kết bạn**: nếu một trong hai phía đã đủ `20/20` bạn thì từ chối chấp nhận lời mời kèm thông báo rõ; khi hủy kết bạn, quan hệ đối xứng bị gỡ ở cả hai phía và hai bên không còn nhận Moment trực tiếp mới của nhau.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-07.1 (Thẻ đã lưu tồn tại sau khi thu hồi)**:
  - *Given* An gửi Moment trực tiếp `"umbrella"` cho Bình và Bình đã lưu về Bộ sưu tập,
  - *When* An thu hồi Moment,
  - *Then* Moment biến mất khỏi widget và lịch sử Moments của Bình, còn Thẻ `"umbrella"` trong Bộ sưu tập giữ nguyên Ảnh, Mức thuộc và lịch ôn.
- **AC-07.2 (Moment là bản chụp cố định)**:
  - *Given* An đã gửi Moment `"umbrella"` với nghĩa `"cái ô"`,
  - *When* An sửa nghĩa trên Thẻ gốc thành `"cái dù"`,
  - *Then* Moment Bình nhận được vẫn hiển thị `"cái ô"`.
- **AC-07.3 (Lưu khi chưa có Track)**:
  - *Given* Bình chỉ có Track Việt–Anh và nhận một Moment tiếng Nhật,
  - *When* Bình bấm *"Lưu về học"*,
  - *Then* ứng dụng đề nghị tạo Track Việt–Nhật trước; nếu đồng ý thì lưu vào Track mới, nếu hủy thì không tạo Thẻ nào.
- **AC-07.4 (Tách bạch Wave 1 không tài khoản & xác thực thống nhất một bước Wave 2 — `ADR-0012`)**:
  - *Given* Bản dựng Wave 1 có `WORDWAY_ENABLE_MOMENTS=false` hoặc người học ở Wave 2 chưa đăng nhập Moments (kể cả khi mở lớp phủ đăng nhập từ Onboarding rồi bấm `← Quay lại`),
  - *When* người học không đăng nhập hoặc hủy xác thực,
  - *Then* không tạo Tài khoản, Onboarding giữ nguyên bước/lựa chọn nháp (không tự hoàn tất), và toàn bộ lõi học ngoại tuyến hoạt động đầy đủ; khi người học hoàn tất Email OTP / Google / Apple trên màn hình thống nhất Wave 2, `POST /api/moments/v1/sessions` tự động đăng nhập hoặc tạo Tài khoản trong một bước mà không yêu cầu nhập ngày sinh.
- **AC-07.5 (Chặn người gửi vẫn bảo toàn Thẻ đã lưu)**:
  - *Given* Bình đã lưu Thẻ từ một Moment của An,
  - *When* Bình chặn An,
  - *Then* mọi Moment của An biến mất khỏi widget và lịch sử của Bình, còn Thẻ đã lưu vẫn ở trong Bộ sưu tập của Bình với nguồn người gửi đã được ẩn.

---

### EPIC-08: Discover & Moment Công khai (`Discover & Public Moments`)

#### Mô tả nghiệp vụ
Cho phép người học khám phá và lưu Thẻ từ cộng đồng ngoài Vòng bạn bè theo đúng ranh giới `QĐ-01`: người gửi chủ động chọn công khai từng Moment, người nhận chủ động bật **Discover**, và toàn bộ thuật toán gợi ý theo Chủ đề/Trình độ chạy ngay trên thiết bị để không lộ Bộ sưu tập lên máy chủ.

#### User Stories tiêu biểu
- **US-08.1**: Là một `ACCOUNT_LEARNER` đã lưu nhiều thẻ về đồ ăn, tôi muốn Discover gợi ý thẻ đồ ăn của người khác cùng ngôn ngữ đích và gần trình độ của tôi để học thêm từ mới.
- **US-08.2**: Là một `ACCOUNT_LEARNER`, tôi muốn chọn công khai riêng từng thẻ, còn mặc định mọi thẻ chỉ gửi cho bạn bè.
- **US-08.3**: Là một `MODERATOR`, tôi muốn mọi Moment công khai bắt buộc qua kiểm duyệt trước khi hiển thị để hạn chế nội dung xấu ngay từ đầu.

#### Yêu cầu chi tiết
1. **Gửi công khai & khám phá**:
   - **F-86** `P0` — Người gửi chủ động chọn công khai cho từng Moment (tách biệt với gửi bạn bè); mặc định mọi Moment chỉ gửi trong Vòng bạn bè. **`ManualCard` không được phép đăng Moment công khai** (chỉ gửi trực tiếp trong Vòng bạn bè).
   - **F-87** `P0` — Người nhận tự bật Discover trong cài đặt (tắt mặc định); xem Discover yêu cầu đã bật Moments (có Tài khoản).
   - **F-88** `P0` — Discover gợi ý Moment công khai cùng ngôn ngữ đích với Track đang học: thiết bị tải từng lô (`50` Moment công khai mới nhất đã duyệt theo `cursor` thời gian duyệt) rồi tự xếp hạng cục bộ theo mức trùng Chủ đề với Bộ sưu tập, Độ khó gần Trình độ, độ mới và loại trừ các Moment đã xem/lưu/báo cáo (`seen_moment_ids` lưu cục bộ).
   - **F-89** `P0` — Xếp hạng chạy hoàn toàn trên thiết bị trong lõi KMP: máy chủ chỉ nhận `targetLanguage` và `cursor`; Bộ sưu tập và Trình độ của người học không rời khỏi thiết bị; Trình độ của người gửi không truyền đi.
   - **F-90** `P0` — Trên Moment công khai chỉ có hai hành động **Lưu** và **Báo cáo**; không có bình luận, theo dõi, nhắn tin hay kết bạn trực tiếp từ Discover (`QĐ-01`).
   - **F-91** `P0` — Moment công khai chỉ hiển thị sau khi vượt qua kiểm duyệt tự động; bắt buộc làm mờ tự động khuôn mặt và biển số xe trên thiết bị (người gửi xem trước và có thể che bổ sung trước khi đăng); nếu người gửi sửa tay `Term` hoặc `Sense` so với Thẻ AI gốc thì chạy thêm bộ lọc chống spam/URL/SĐT và kiểm khớp cơ bản ngôn ngữ đích trước khi duyệt; người gửi chỉ hiện bằng tên hiển thị.
   - **F-92** `P1` — Moment công khai không đặt hạn ngắn hạn theo người gửi, nhưng tự động rút khỏi Discover và xóa cứng ảnh khỏi Object Storage sau **`90 ngày` không có lượt lưu mới**; người gửi rút lại được bất kỳ lúc nào (xóa cứng media trong `24 giờ`, không xóa Thẻ người khác đã lưu).
2. **Ngoại lệ EPIC-08**:
   - **EC-41** `P0` — **Trạng thái ngày đầu (cold start) & trạng thái rỗng trên Discover**: nạp sẵn bộ thẻ mẫu chính chủ (`20–30` Moment cho mỗi ngôn ngữ đích, gắn nhãn rõ *"Từ Wordway"*) và tự hạ ưu tiên khi Moment của người dùng thật tăng lên; khi người học đã xem hết mọi Moment khả dụng cùng ngôn ngữ đích, hiển thị trạng thái rỗng thân thiện gợi ý học bằng camera hoặc chuyển Track — không bao giờ trộn ngôn ngữ khác hay nội dung chưa duyệt.
   - **EC-42** `P0` — **Moment công khai bị rút lại hoặc ẩn sau khi danh sách vừa tải xuống**: khi người xem bấm mở hoặc Lưu, máy chủ báo không còn khả dụng; ứng dụng gỡ Moment đó khỏi danh sách Discover hiện tại và thông báo ngắn gọn.

#### Tiêu chí nghiệm thu (Acceptance Criteria)
- **AC-08.1 (Người lạ không bao giờ lên widget)**:
  - *Given* Bình đã bật Discover và Chi (ngoài Vòng bạn bè của Bình) đăng một Moment công khai đã qua kiểm duyệt,
  - *When* widget màn hình chính của Bình làm mới,
  - *Then* widget chỉ hiển thị Moment trực tiếp từ bạn trong Vòng; Moment của Chi chỉ xuất hiện trong mục Discover.
- **AC-08.2 (Bộ sưu tập không rời thiết bị)**:
  - *Given* Bình mở Discover với Track Việt–Anh,
  - *When* ứng dụng gọi API Discover,
  - *Then* yêu cầu mạng chỉ gửi `targetLanguage` và `cursor` (lô 50 mục), không chứa Từ, Chủ đề, Trình độ hay dữ liệu Bộ sưu tập; thứ tự hiển thị được xếp trên thiết bị.
- **AC-08.3 (Chưa duyệt thì chưa hiện)**:
  - *Given* Chi gửi một Moment công khai và kiểm duyệt tự động chưa trả kết quả đạt,
  - *When* bất kỳ người học nào mở Discover,
  - *Then* Moment của Chi không xuất hiện; nếu kiểm duyệt từ chối, Moment không bao giờ hiển thị công khai và Chi thấy trạng thái *"Không được duyệt"* kèm lý do khái quát trong lịch sử.
- **AC-08.4 (Cold start & hết nội dung sạch)**:
  - *Given* Bình mở Discover cho Track Việt–Pháp khi chưa có Moment người dùng thật nào và Bình đã xem hết bộ mẫu *"Từ Wordway"* tiếng Pháp,
  - *When* danh sách Discover tải xong,
  - *Then* ứng dụng hiển thị trạng thái rỗng thân thiện và không hiển thị Moment tiếng Anh hay Moment đang chờ duyệt.

---

## 7. Kiến trúc Hệ thống & Mô hình Dữ liệu Chuẩn (System Architecture & Data Model)

### 7.1. Kiến trúc tổng thể & Tổ chức Monorepo
Toàn bộ dự án tổ chức trong **một Monorepo duy nhất** (`mobile/`, `server/`, `inference/`, `contracts/` chứa OpenAPI & JSON Schema dùng chung để kiểm chứng tự động trên CI giữa KMP, TypeScript và Python — `QĐ-03`, `ADR-0005`).

- **Lõi KMP `shared` (`mobile/shared`)**: Chứa toàn bộ Domain Models, quy tắc nghiệp vụ (`Card` dedup, FSRS-5/Recall, `Mastery`, `Streak` + `EC-28`, máy trạng thái minigame, xếp hạng Discover cục bộ, chiến lược ASR ngoại tuyến `OfflineAsrStrategy`), `SQLDelight` (migration `1.sqm`–`6.sqm`), lớp mạng (`CloudEngine`, `HttpMomentsTransport`), hàng đợi `QueuedAsk` và **5 module theo miền của `WordwayCore` cùng các `StateFlow` slice** (nối trực tiếp vào Compose và SwiftUI `@Observable` qua SKIE — `ADR-0008`, `ADR-0013`).
- **Tầng Native (`mobile/android`, `mobile/ios`)**: Chứa giao diện (`Jetpack Compose` / `SwiftUI`), `Camera`, `Audio/Mic`, adapter `LocalEngine` (`LiteRT/MediaPipe` + tùy chọn `AICore`), phát hiện & làm mờ khuôn mặt/biển số (`ML Kit` / `Vision`), `App Attestation` (`Play Integrity` / `App Attest`), `Push` (`FCM` / `APNs`) và `Widget` (`App Widget` / `WidgetKit`).
- **Máy chủ (`server/`)**: TypeScript **Modular Monolith** gồm hai module triển khai độc lập (**Cloud** và **Moments**) cùng **Web Admin/Moderation nội bộ tối giản** (khóa sau SSO/VPN cho `ADMIN` và `MODERATOR`), và các container suy luận GPU Python (`inference/`) chỉ nhận việc từ hàng đợi nội bộ.

```mermaid
flowchart TB
  subgraph Device["Thiết bị người học (Android / iOS)"]
    UI["Tầng Native\n(Compose / SwiftUI · Camera · Audio · Attestation · Blur)"]
    CORE["Lõi KMP shared\n(Domain · FSRS-5 · WordwayCore 5 Modules · Discover Ranking · QueuedAsk)"]
    ENGINE["Lớp Engine\n(LocalEngine / CloudEngine)"]
    LOCALAI["Runtime Offline chính\n(LiteRT / MediaPipe + tùy chọn AICore)"]
    DB[("SQLite (SQLDelight)\nmã hóa mức hệ điều hành")]
    WIDGET["Widget màn hình chính\n(App Widget / WidgetKit)"]
  end

  subgraph Server["Máy chủ Wordway (TypeScript Modular Monolith + Admin Web)"]
    GW["API Gateway\n(versioning, App Attestation, rate limit, auth)"]
    CLOUD["Module Cloud\n/api/cloud/v1"]
    MOMENTS["Module Moments\n/api/moments/v1"]
    ADMINWEB["Web Admin & Moderation\n(SSO/VPN nội bộ)"]
    QUEUE["Hàng đợi suy luận nội bộ"]
  end

  subgraph Inference["Suy luận GPU (Python)"]
    VLM["Gemma 4\n(ngôn ngữ-thị giác)"]
    ASR["Parakeet\n(ASR)"]
    PAM["Mô-đun chấm phát âm"]
  end

  subgraph Storage["Lưu trữ & Dịch vụ"]
    PG[("PostgreSQL")]
    OBJ[("Object Storage S3/R2\n(chỉ ảnh vuông Moment)")]
    PUSH["FCM / APNs"]
    MOD["Kiểm duyệt tự động\n(ảnh & văn bản)"]
  end

  UI --> CORE --> ENGINE
  CORE <--> DB
  ENGINE --> LOCALAI
  ENGINE -->|"Chế độ Cloud, có đồng ý + Attestation"| GW
  CORE -->|"Moments, có Tài khoản"| GW
  ADMINWEB --> CLOUD & MOMENTS
  GW --> CLOUD & MOMENTS
  CLOUD --> QUEUE --> VLM & ASR & PAM
  CLOUD --> PG
  MOMENTS --> PG & OBJ & PUSH & MOD
  PUSH --> WIDGET
```

### 7.2. Pipeline xử lý Lượt hỏi
Camera + Micro → **ASR streaming** → **Mô hình đa phương thức (Gemma 4 / Gemini Nano)** → **Phản hồi có cấu trúc gắn nhãn ngôn ngữ** → **TTS đa giọng** → Loa + Thẻ ứng viên.

- **Hai lượt xử lý song song**: Lượt 1 phát luồng văn bản kèm thẻ XML nội tuyến để TTS đổi ngôn ngữ giữa câu ngay lập tức; lượt 2 chạy nền trích xuất JSON có cấu trúc cho Thẻ ứng viên (`F-10`). Người học nghe ngay mà không chờ trích xuất Thẻ.
- **Mô-đun hóa**: Từng thành phần nâng cấp hoặc thay thế độc lập. Dù Gemma 4 xử lý được âm thanh trực tiếp, kiến trúc tham chiếu của Google giao phiên âm và tổng hợp giọng cho các mô hình giọng nói chuyên biệt nhỏ hơn để giảm độ trễ; Wordway đi theo hướng này.
- **Nhánh chấm phát âm**: Tách độc lập hoàn toàn khỏi đầu ra ASR (mục 7.5).

### 7.3. Lựa chọn runtime theo nền tảng

| Nền tảng | Hướng tích hợp | Ghi chú |
| :--- | :--- | :--- |
| **Android** | **LiteRT / MediaPipe** làm runtime chuẩn chính cho VLM (`QĐ-04`, `ADR-0002`); **ONNX Runtime (`onnxruntime-android` MIT)** chạy pipeline giọng nói đa mô hình thực tế (`Supertonic 3` TTS 4 mô hình, `Zipformer-vi` 80-mel Kaldi Fbank RNN-T, `Whisper-base` 80-mel Log-Mel KV-cache kèm `RmsVadEndpointDetector`, `ADR-0013`); `ML Kit GenAI / AICore` chỉ làm adapter tăng tốc tùy chọn; `Android SpeechRecognizer` & Android TTS làm dự phòng OS (`F-54`); ML Kit cho phát hiện khuôn mặt/chữ khi làm mờ | Phủ được máy Android tầm trung tại Việt Nam không có AICore, chạy giọng nói ONNX thật trên thiết bị không dùng `espeak-ng`, và giữ đồng nhất hành vi với iOS; Wordway tự quản lý gói mô hình (`F-27`) |
| **iOS** | **MediaPipe Tasks với LiteRT** đóng gói `.litertlm` (`QĐ-04`); mô hình tham chiếu: Parakeet-TDT 0.6B (ASR), Kokoro-82M / PocketTTS 100M / Phonon 31M (TTS); `SFSpeechRecognizer` offline làm dự phòng ASR ngôn ngữ đích; Vision framework cho phát hiện khuôn mặt/chữ khi làm mờ | Cùng họ mô hình và cùng runtime cốt lõi với Android; phân phối gói mô hình 3 lớp thống nhất (`F-27`) |
| **Kính Android XR** *(sau v1.0)* | Thư viện Jetpack Projected (alpha) nối điện thoại với kính | Điện thoại làm đầu xử lý, kính làm thiết bị thu/phát |

### 7.4. Kiến trúc lai Offline / Cloud
- **Lớp `Engine`**: Hai bản triển khai `LocalEngine` và `CloudEngine`, cùng giao diện và cùng lược đồ Phản hồi (`F-08`, `F-10`, `F-62`, xác thực qua `contracts/`). Giao diện, Thẻ, ôn tập, minigame và tiến độ không phụ thuộc chế độ; Thẻ và Ảnh luôn lưu trên thiết bị ở cả hai chế độ. Chế độ Offline giữ thuần khiết 100%, không gọi lẻ PAM Cloud (`F-68`).
- **Luồng chọn chế độ**: Mở lần đầu → đánh giá thiết bị (`F-32`) → xếp Nhóm thiết bị và đề xuất → người học chọn (Cloud bắt buộc qua `F-34`) → chuyển đổi bất kỳ lúc nào (`F-38`).
- **Máy chủ Cloud (Stateless + App Attestation)**: Module Cloud nhận yêu cầu multipart, định danh bằng `X-Device-Id` gắn chứng thực bắt buộc **Play Integrity API / App Attest** (`QĐ-05`), giới hạn tần suất và hạn mức ngày (`F-40`), có versioning API. Máy chủ hoàn toàn stateless: với câu hỏi nối tiếp trên ảnh (`F-13`), thiết bị gửi kèm lại ngữ cảnh phiên ngắn hạn (gồm ảnh gốc) và máy chủ xóa ngay sau mỗi lượt (`F-41`). Suy luận chạy trên container Docker với cùng họ mô hình như Chế độ Offline (Gemma 4, Parakeet) và PAM. PRD cam kết **cùng họ mô hình và cùng lược đồ** (đo độ lệch chéo bằng bộ kiểm thử theo `EC-34`). Wordway tự dựng cụm suy luận để kiểm soát chi phí và quyền riêng tư thay vì gọi API bên thứ ba.
- **TTS ở Chế độ Cloud**: Máy chủ chỉ trả văn bản đã gắn nhãn ngôn ngữ; thiết bị tự đọc bằng TTS cục bộ để giảm băng thông và độ trễ (thiếu gói giọng xử lý theo `EC-09`). Nếu spike `M0` cho thấy TTS trên máy Nhóm C chuyển ngôn ngữ giữa câu kém thì chuyển sang máy chủ trả âm thanh tổng hợp sẵn.
- **Hạ tầng**: Đóng gói Docker; tầng API có thể chạy trên PaaS (ví dụ Render), còn cụm suy luận GPU cần nhà cung cấp GPU chuyên dụng chốt tại `M0`. Không lưu lịch sử ảnh hay âm thanh (`F-41`).

| Khía cạnh | Chế độ Offline | Chế độ Cloud |
| :--- | :--- | :--- |
| Thiết bị mục tiêu | Nhóm A, Nhóm B đạt thử độ trễ | Nhóm C, hoặc người học không muốn tải gói lớn |
| Mạng | Không cần sau khi tải gói | Cần mạng (có hàng đợi `F-39` khi mất mạng) |
| Quyền riêng tư | Ảnh và giọng nói ở lại hoàn toàn trên máy | Gửi lên máy chủ khi đã đồng ý, xóa ngay sau xử lý (`F-41`) |
| Độ trễ | Phụ thuộc phần cứng máy | Phụ thuộc mạng và tải GPU |
| Chi phí vận hành | Thấp | Chi phí GPU tăng theo số lượt Cloud |
| Chấm phát âm | Trên máy nếu spike `M0` đạt; ngược lại chỉ `WordCheck` | Đầy đủ (mục 7.5) |
| Thẻ, ôn tập, minigame, tiến độ | Lưu cục bộ, giống nhau hoàn toàn | Lưu cục bộ, giống nhau hoàn toàn |

**Nguyên tắc**: Chế độ Cloud là lựa chọn chủ động và không bao giờ tự bật; biểu tượng chế độ luôn hiển thị (`F-37`) và luôn có đường quay về Offline nếu máy đủ cấu hình.

### 7.5. Mô-đun chấm điểm phát âm (PAM)
Âm thanh người học đọc + Từ tham chiếu → **(1) Tiền xử lý** (chuẩn hóa 16 kHz, cắt khoảng lặng, kiểm tra chất lượng thu) → **(2) Âm vị kỳ vọng** (từ điển phát âm + G2P cho từ ngoài từ điển) → **(3) Bộ nhận dạng âm vị** (chuỗi âm vị thực nghe) → **(4) Căn chỉnh & chấm từng âm** (so khớp kỳ vọng vs nghe được kèm điểm GOP/xác suất) → **(5) Chấm tổng hợp** (công thức có trọng số ở bản đầu, hồi quy hiệu chỉnh về sau) → **(6) Ánh xạ lỗi thành phản hồi** (tô màu âm sai, gợi ý luyện).

- **Chế độ Cloud**: Dựng PAM theo hướng bộ nhận dạng âm vị, căn chỉnh và chấm có trọng số (lấy OpenPronounce làm điểm xuất phát), đặt cùng cụm suy luận GPU.
- **Chế độ Offline**: PAM lượng tử hóa trên máy nếu spike `M0` đạt; nếu không, chỉ chạy `WordCheck`.
- **Tiêu chí nhận trước khi bật cho người học** (xác nhận ở `M0`–`M3`): tương quan Pearson/Spearman giữa điểm máy và điểm người chấm `>= 0,6` trên bộ kiểm thử người học tiếng Việt; tỷ lệ báo sai khi người học đọc đúng `<= 10%`; độ lệch giữa Offline và Cloud nằm trong ngưỡng chốt sau spike.

Lược đồ đầu ra rút gọn (`F-62`), dùng chung cho cả hai Chế độ xử lý (`overall` lưu nội bộ để hiệu chỉnh/so sánh, giao diện `v1.0` hiển thị theo `band`):

```json
{
  "overall": 78,
  "band": "CLOSE",
  "confidence": 0.7,
  "model_version": "pam-0.1",
  "words": [
    {
      "text": "cup",
      "score": 82,
      "phonemes": [
        { "expected": "k", "heard": "k", "score": 95 },
        { "expected": "ʌ", "heard": "ɑ", "score": 60, "error": "substitution" },
        { "expected": "p", "heard": null, "score": 0, "error": "omission" }
      ]
    }
  ]
}
```

### 7.6. Sơ đồ Thực thể Liên kết trên thiết bị (On-device ERD)

```mermaid
erDiagram
  learner_profile ||--o{ tracks : "học"
  tracks ||--o{ asks : "chứa lượt hỏi"
  asks ||--o| responses : "được trả lời"
  tracks ||--o{ cards : "Bộ sưu tập"
  responses ||--o{ cards : "tạo ra"
  cards ||--o{ card_photos : "có ảnh"
  cards }o--o| trips : "gắn chuyến đi"
  cards }o--o| topics : "thuộc chủ đề"
  tracks ||--o{ trips : "có"
  cards ||--o{ recalls : "lượt nhớ"
  cards ||--o{ pronunciation_attempts : "đọc thử"
  pronunciation_attempts ||--o| recalls : "có thể sinh"
  learner_profile ||--o{ model_packs : "quản lý"
  learner_profile ||--o{ consents : "đồng ý"
```

### 7.7. Sơ đồ Thực thể Liên kết trên máy chủ (Server ERD)

```mermaid
erDiagram
  accounts ||--o{ friendships : "kết bạn đối xứng"
  accounts ||--o{ friend_invites : "mời"
  accounts ||--o{ moments : "gửi"
  moments ||--o{ moment_recipients : "gửi trực tiếp đến"
  moments ||--o{ moment_saves : "được lưu"
  moments ||--o| moderation_cases : "kiểm duyệt"
  accounts ||--o{ reports : "báo cáo"
  reports }o--|| moments : "về"
  accounts ||--o{ blocks : "chặn"
  accounts ||--o{ push_tokens : "nhận thông báo"
  device_quotas ||--o{ cloud_request_metrics : "số liệu ẩn danh"
```

### 7.8. Từ điển Bảng dữ liệu Cốt lõi (Core Tables)

| Nhóm | Tên bảng chuẩn hóa | Mô tả chức năng chính |
| :--- | :--- | :--- |
| **Thiết bị — Hồ sơ** | `learner_profile` | Ngôn ngữ mẹ đẻ (`vi` ở `v1.0`), Track đang học, `onboarding_completed`, `daily_goal_minutes`, tổng XP tích lũy `total_xp` (`5.sqm`), Chế độ xử lý, Nhóm thiết bị, cài đặt âm thanh/TTS (tự lưu, minigame, Discover, Rảnh tay, Tiết kiệm pin). |
| | `tracks` | Track: cặp `(native_language, target_language)`, Trình độ, cấu hình lịch ôn. |
| | `consents` | Lịch sử đồng ý/rút lại Chế độ Cloud, phân tích ẩn danh, lưu bản thu phát âm và gửi dữ liệu báo lỗi. |
| | `model_packs` | Gói mô hình 3 lớp đã tải: nhóm gói (lõi / ngôn ngữ đích / PAM), phiên bản, dung lượng, checksum, tiến độ tải. |
| **Thiết bị — Học** | `asks` & `responses` | Lượt hỏi (gồm `QUEUED` chờ Cloud tối đa 10 lượt / TTL 7 ngày; bảng `scenario_sessions` cũ đã được gỡ sạch qua migration `6.sqm` theo `ADR-0013`) và Phản hồi đã chia đoạn theo ngôn ngữ, đánh giá hữu ích (`F-15`). |
| | `cards` & `card_photos` | Thẻ (`canonical_term`, `part_of_speech`, Từ, Nghĩa, phiên âm, ví dụ, Độ khó, `completeness`, `origin`, `is_user_edited`, nguồn người gửi, trạng thái FSRS-5, Mức thuộc) và các Ảnh nén (`<= 1080 px`, đánh dấu ảnh bìa) gắn với Thẻ. |
| | `trips` & `topics` | Chuyến đi do người học tạo và Chủ đề do mô hình gán. |
| | `recalls` | Lượt nhớ: Thẻ, kết quả đúng/sai, nguồn (`REVIEW` / `MINIGAME` / `PRONUNCIATION`), thời điểm UTC & ngày địa phương; nguồn dữ liệu cho lịch ôn FSRS-5, Mức thuộc, Ngày học. |
| | `pronunciation_attempts` | Kết quả chấm theo lược đồ `F-62` hoặc `WordCheck`, phiên bản mô hình; bản thu chỉ lưu khi người học chọn. |
| | `moments_cache` | Bản sao Moment nhận được gần nhất cho widget và lịch sử khi mất mạng; danh sách `seen_moment_ids` cục bộ cho Discover (`F-88`); hàng đợi Moment chờ gửi lại (`EC-36`). |
| **Máy chủ — Cloud** | `device_quotas` | Hạn mức ngày (mặc định `20 asks + 30 PAM`) và tần suất theo mã thiết bị ẩn danh đã chứng thực (`X-Device-Id`). |
| | `cloud_request_metrics` | Số liệu kỹ thuật ẩn danh: độ trễ, mã lỗi, phiên bản mô hình, chi phí mỗi lượt; không chứa ảnh, âm thanh hay nội dung câu hỏi. |
| | `runtime_configs` | Cấu hình động do `ADMIN` quản lý: hạn mức ngày, phiên bản API tối thiểu, ngưỡng `DeviceTier` (Android/iOS), manifest gói mô hình (`F-42`). |
| **Máy chủ — Moments** | `accounts` | Tài khoản (email đã băm & mã hóa / định danh Google hoặc Apple), tên hiển thị, trạng thái khóa/tạm khóa đăng công khai, cờ bật Discover (cột `date_of_birth` & `age_attested_16_plus` cũ được nới lỏng `NULL`/gỡ ràng buộc qua migration tiến tới `004_moments_drop_age_gate.sql` theo `ADR-0012`). |
| | `friendships`, `friend_invites` | Quan hệ bạn bè **đối xứng hai chiều** (`account_a < account_b`, giới hạn `<= 20` bạn mỗi phía) và lời mời kết bạn (liên kết, mã). |
| | `moments` & `moment_recipients` | Moment (bản chụp Thẻ gồm Từ/Nghĩa, khóa **ảnh vuông** trên object storage — không lưu âm thanh, `visibility`, `is_official_seed`, thời hạn `7d`/`90d`, trạng thái kiểm duyệt/lý do từ chối) và danh sách người nhận Moment trực tiếp. |
| | `moment_saves` | Ai đã lưu Moment nào (hiển thị cho người gửi theo `F-79`, cập nhật `last_saved_at` cho vòng đời 90 ngày của Moment công khai). |
| | `moderation_cases`, `reports`, `blocks` | Hàng chờ kiểm duyệt (kèm nhật ký quyết định `MODERATOR`), báo cáo vi phạm và quan hệ chặn. |
| | `push_tokens` | Token FCM/APNs của một hoặc nhiều thiết bị thuộc cùng Tài khoản để cập nhật widget và gửi thông báo. |

---

## 8. Đặc tả Hợp đồng Tích hợp (API Contracts)

Toàn bộ lược đồ yêu cầu/phản hồi (`F-08`, `F-10`, `F-62`) và đặc tả OpenAPI được quản lý tập trung tại thư mục `contracts/` trong Monorepo và kiểm chứng tự động trên CI (`ADR-0005`).

### 8.1. API Chế độ Cloud (`/api/cloud/v1`)
- **Xác thực client**: Header `X-Device-Id` (UUID ẩn danh), `X-App-Version` và token chứng thực ứng dụng bắt buộc (`X-App-Attestation`: Play Integrity API trên Android / App Attest trên iOS); áp rate-limit theo IP/subnet và hạn mức theo `device_quotas` (`F-40`, `EC-25`, `QĐ-05`). Mọi yêu cầu tạo/sửa đều bắt buộc kèm `Idempotency-Key`.
- **Phiên bản**: Ứng dụng cũ không tương thích nhận mã lỗi chuẩn kèm thông báo cập nhật (`EC-23`).
- **Nhóm Endpoint cho thiết bị (`DEVICE_CLIENT`)**:
  - `GET /config`: Phiên bản API tối thiểu, giới hạn kích thước yêu cầu, hạn mức còn lại trong ngày, ngưỡng `DeviceTier` (Android/iOS) và danh sách manifest gói mô hình 3 lớp.
  - `POST /asks`: Yêu cầu multipart (ảnh đã nén/xóa EXIF nếu có, âm thanh hoặc câu hỏi dạng chữ, cửa sổ ngữ cảnh phiên ngắn hạn từ client nếu là hỏi nối tiếp tối đa 3 lượt, ngôn ngữ mẹ đẻ, ngôn ngữ đích, Trình độ). Trả về luồng `text/event-stream`: các đoạn Phản hồi gắn nhãn ngôn ngữ theo thứ tự (`F-08`), tiếp theo là Thẻ ứng viên theo lược đồ `F-10`. Máy chủ hoàn toàn stateless, chỉ trả văn bản và xóa media ngay sau xử lý; thiết bị đọc bằng TTS cục bộ (mục 7.4).
  - `DELETE /asks/:askId`: Hủy yêu cầu đang chạy khi người học rút lại đồng ý (`EC-27`); máy chủ xác nhận không còn dữ liệu của yêu cầu.
  - `POST /pronunciation-assessments`: Multipart (âm thanh, văn bản tham chiếu, ngôn ngữ); trả về kết quả theo lược đồ `F-62`.
  - `POST /feedback`: Gửi đánh giá hữu ích Phản hồi (`F-15`) hoặc báo lỗi chấm phát âm (`F-70`); mặc định chỉ gồm metadata ẩn danh, chỉ kèm nội dung/âm thanh khi cờ đồng ý của người học bật.
- **Nhóm Endpoint quản trị (`ADMIN`, `F-42`, truy cập qua Web Admin nội bộ SSO/VPN)**:
  - `PUT /admin/config`: Cập nhật hạn mức Cloud hằng ngày, phiên bản API tối thiểu, ngưỡng `DeviceTier` và manifest phiên bản mô hình.
  - `GET /admin/metrics`: Truy vấn số liệu kỹ thuật ẩn danh theo ngày/phiên bản (độ trễ `P50/P90`, tỷ lệ lỗi, chi phí ước tính mỗi lượt).

### 8.2. API Moments (`/api/moments/v1`)
- **Xác thực client**: Token phiên của Tài khoản (`Authorization: Bearer <token>`).
- **Nhóm Endpoint cho người học (`ACCOUNT_SESSION`)**:
  - `POST /auth/email-otp` · `POST /sessions` · `POST /sessions/refresh` · `DELETE /sessions/me` · `POST /accounts` · `DELETE /accounts/me`: Cấp mã Email OTP 6 số, đăng nhập hoặc tạo mới Tài khoản thống nhất một bước (`POST /sessions`, Email OTP / Google / Apple, không dùng SMS OTP, không yêu cầu ngày sinh — `F-71`, `ADR-0009`, `ADR-0012`), xoay vòng phiên `24h`/`30d`, đăng xuất phiên hiện tại không phá hủy dữ liệu cục bộ, và xóa Tài khoản cùng toàn bộ Moment đã gửi (`F-85`).
  - `POST /friends/invites` · `POST /friends/invites/:code/accept` · `DELETE /friends/:accountId`: Mời, chấp nhận lời mời đối xứng hai chiều (kiểm tra trần `20` bạn ở cả hai phía) và hủy kết bạn (`F-76`, `EC-40`).
  - `POST /media/uploads`: Cấp Presigned PUT URL ngắn hạn để tải **ảnh vuông** của Moment lên object storage (mục 8.3; không tải tệp âm thanh).
  - `POST /moments`: Gửi Moment với `visibility = DIRECT` (kèm danh sách bạn nhận trong Vòng và TTL `24h`/`7d`/`30d`) hoặc `PUBLIC` (từ chối `ManualCard`, gắn cờ `is_user_edited` để kiểm duyệt tăng cường theo `F-86`, `F-91`).
  - `PATCH /moments/:momentId` · `DELETE /moments/:momentId`: Đổi thời hạn hiển thị hoặc thu hồi Moment (`F-78`, `F-92`).
  - `GET /moments/inbox` · `GET /moments/sent`: Moment trực tiếp đã nhận và đã gửi kèm trạng thái kiểm duyệt (`F-77`).
  - `POST /moments/:momentId/saves`: Ghi nhận việc lưu; Thẻ được tạo cục bộ trên thiết bị (`F-75`, `F-79`). Trả mã `410 Gone` nếu Moment đã bị rút hoặc ẩn (`EC-42`).
  - `PUT /settings/discover` · `GET /discover?targetLanguage=&cursor=&limit=50`: Bật/tắt Discover; lấy từng lô `50` Moment công khai đã qua kiểm duyệt (kèm mẫu chính chủ *"Từ Wordway"* khi cold start) chỉ lọc theo `targetLanguage`, thiết bị tự xếp hạng (`F-87`–`F-89`).
  - `POST /reports` · `POST /blocks`: Báo cáo Moment/Tài khoản và chặn người dùng (`F-83`, `EC-37`).
  - `POST /push-tokens`: Đăng ký token FCM/APNs cho widget và thông báo.
- **Nhóm Endpoint kiểm duyệt (`MODERATOR`, `F-83`, truy cập qua Web Moderation nội bộ SSO/VPN)**:
  - `GET /admin/moderation-cases` · `POST /admin/moderation-cases/:caseId/decision`: Xem hàng chờ và ra quyết định kiểm duyệt (duyệt, ẩn Moment kèm lý do tổng quát, cảnh cáo).
  - `POST /admin/accounts/:accountId/suspend` · `DELETE /admin/accounts/:accountId/suspend`: Khóa hoặc mở khóa Tài khoản vi phạm; khi khóa tự động gỡ mọi Moment của tài khoản đó (`EC-38`).

### 8.3. Quy trình tải ảnh & vòng đời Media của Moment
- Trước khi tải lên, thiết bị nén **ảnh vuông**, xóa EXIF (`F-82`), phát hiện tự động khuôn mặt/biển số trên thiết bị để gợi ý làm mờ (bắt buộc làm mờ với Moment công khai, `F-81`, `F-91`). Không tải tệp âm thanh từ thiết bị người gửi; phát âm được tổng hợp bằng TTS trên máy người nhận (`F-72`).
- Thiết bị xin Presigned PUT URL ngắn hạn, tải ảnh trực tiếp lên object storage; máy chủ xác minh kích thước, định dạng MIME và mã băm trước khi gắn vào Moment.
- Moment chỉ hiển thị cho người nhận sau khi kiểm duyệt tự động đạt (`F-81`, `F-91`); bucket riêng tư, chỉ truy cập qua URL có thời hạn.
- **Dọn rác Object Storage**: Ảnh của Moment hết hạn (`7 ngày` mặc định cho trực tiếp, `90 ngày` không có lượt lưu mới cho công khai), bị thu hồi, bị `MODERATOR` ẩn hoặc bị xóa Tài khoản đều bị **xóa cứng khỏi Object Storage trong vòng `24 giờ`** (`F-78`, `F-85`, `F-92`).

### 8.4. Phân phối gói mô hình (3 lớp)
- Mỗi gói có manifest quản lý qua `contracts/` và `GET /api/cloud/v1/config` (phiên bản, dung lượng, checksum từng tệp); hỗ trợ tải theo đoạn để tiếp tục khi gián đoạn (`EC-16`) và chỉ kích hoạt khi checksum đạt (`EC-17`).
- Cả **Android và iOS** dùng chung kiến trúc phân phối **3 lớp gói LiteRT/MediaPipe** do Wordway quản lý (`QĐ-04`, `F-27`): (1) Gói lõi Offline, (2) Gói ngôn ngữ đích tải theo Track, và (3) Gói PAM tùy chọn; trên dòng flagship Android hỗ trợ AICore, ứng dụng có thể dùng adapter AICore tăng tốc tùy chọn.

---

## 9. Yêu cầu Phi chức năng (Non-Functional Requirements — NFRs)

Mọi mục tiêu dưới đây là ngưỡng đề xuất, được xác nhận và hiệu chỉnh bằng spike kỹ thuật (`M0`). Các số liệu WER, tốc độ ASR và TTS do Google công bố đo trên NPU hiện đại; Wordway phải tự đo lại độ chính xác, bộ nhớ, nhiệt và pin trên danh sách thiết bị mục tiêu trước khi cam kết.

### 9.1. Hiệu năng & Độ trễ (Performance)
- **Độ trễ đến âm thanh đầu tiên (Chế độ Offline)**: `P50 < 3 giây`, `P90 < 5 giây` trên thiết bị Nhóm A.
- **Độ trễ đến âm thanh đầu tiên (Chế độ Cloud)**: `P90 < 6 giây` trên mạng 4G ổn định (đã tính thời gian truyền mạng).
- **Chấm phát âm (Chế độ Cloud)**: Trả kết quả cho một từ `< 2 giây`.
- **Minigame**: Mở ván `< 2 giây`, giữ tốc độ khung hình `>= 30 fps` trên thiết bị mục tiêu.
- **Gửi Moment trực tiếp**: Moment xuất hiện trên widget của bạn bè trong `<= 10 giây` khi hai bên có mạng (trong giới hạn cơ chế push của OS, xem `EC-39`).

### 9.2. Chất lượng Mô hình (Model Quality)
- **ASR**: WER `< 15%` với tiếng Việt và tiếng Anh trong môi trường văn phòng; đo và ghi nhận riêng môi trường ồn.
- **Nhận diện vật thể & chữ in**: `>= 90%` trên bộ kiểm thử nội bộ 500 ảnh vật dụng, biển báo, thực đơn.
- **Chấm phát âm (PAM)**: Đạt tiêu chí nhận ở mục 7.5 trước khi bật cho người học.
- **Nhất quán giữa Offline/Cloud và Android/iOS**: Bộ kiểm thử chạy song song trên Offline Android (LiteRT/MediaPipe + tùy chọn AICore), Offline iOS (MediaPipe/LiteRT) và Cloud để đo độ lệch Phản hồi và kết quả chấm (`EC-34`); lưu phiên bản mô hình đi kèm kết quả.

### 9.3. Quyền riêng tư & Bảo mật (Privacy & Security)
- **Mặc định không rời thiết bị**: Không gửi ảnh, âm thanh hay nội dung câu hỏi ra ngoài thiết bị theo mặc định; chỉ dữ liệu người học chủ động gửi qua Moments hoặc gửi xử lý sau khi đồng ý Cloud (`F-34`) mới rời máy.
- **Không lưu dữ liệu trên máy chủ Cloud**: Máy chủ hoàn toàn stateless, ảnh và âm thanh xóa ngay sau từng lượt xử lý (`F-41`); chỉ lưu số liệu kỹ thuật ẩn danh; mọi request bắt buộc App Attestation (`QĐ-05`).
- **Dữ liệu cục bộ**: Thẻ, Ảnh (đã nén `<= 1080 px` và xóa EXIF vị trí ngay khi lưu) và lịch ôn lưu trong SQLite cục bộ có mã hóa ở mức hệ điều hành; không có đồng bộ ảnh ngầm.
- **Phân tích sử dụng**: Chỉ thu sự kiện ẩn danh không chứa ảnh/âm thanh/câu hỏi, kèm công tắc tắt trong cài đặt.
- **Moments**: Xóa EXIF trên thiết bị trước khi tải lên; không tải bản ghi giọng nói người gửi (phát âm tổng hợp bằng TTS trên máy người nhận); object storage riêng tư chỉ lưu ảnh vuông, truy cập qua URL có thời hạn và xóa cứng trong `24 giờ` khi hết hạn/thu hồi/gỡ; thông tin Tài khoản (email / định danh Google, Apple) lưu dạng băm và mã hóa; xếp hạng Discover chạy trên thiết bị (`F-89`).
- **Tách bạch AI khỏi Moments**: Module Moments không gọi mô hình đám mây để sinh nội dung học; suy luận AI máy chủ chỉ diễn ra trong Module Cloud khi người học chọn.

### 9.4. Pin, Bộ nhớ & Dung lượng (Device Resources)
- **Pin và nhiệt**: Một phiên học liên tục 10 phút không gây nóng máy đến mức giảm xung nhịp rõ rệt; mức hao pin đo cụ thể theo từng mẫu máy ở `M0`.
- **Bộ nhớ**: Không bị hệ điều hành đóng ứng dụng trong phiên thông thường trên thiết bị tối thiểu hỗ trợ (`EC-18`).
- **Dung lượng**: Hiển thị rõ tổng dung lượng gói mô hình trước khi tải; mặc định gợi ý tải qua Wi-Fi (`F-27`).
- **Offline thực sự**: 100% luồng học cốt lõi chạy ổn định khi bật chế độ máy bay ở Chế độ Offline sau khi đã tải mô hình.

### 9.5. Khả dụng & Vận hành máy chủ (Availability & Operations)
- **Chế độ Cloud**: Tỷ lệ yêu cầu thành công `>= 99%`; áp dụng hạn mức mỗi thiết bị/ngày; theo dõi chi phí GPU mỗi lượt theo thời gian thực.
- **Kiểm duyệt Moments**: Mọi ảnh đều qua kiểm duyệt tự động trước khi hiển thị; báo cáo vi phạm xử lý trong `P90 < 24 giờ`.
- **Chi phí vận hành Moments**: Theo dõi chi phí lưu trữ, băng thông và kiểm duyệt trên mỗi người dùng hoạt động hằng tuần với ngưỡng cảnh báo tự động.
- **Bao phủ kiểm thử**: 100% ngoại lệ `P0` (`EC-01`–`EC-42`) có ca kiểm thử đạt trước phát hành `v1.0`.

### 9.6. Khả năng truy cập (Accessibility)
- Hỗ trợ đầy đủ **TalkBack** (Android) và **VoiceOver** (iOS) cho toàn bộ luồng cốt lõi, thẻ ôn tập và điều hướng tab.
- Hỗ trợ cỡ chữ động theo cài đặt hệ thống (Dynamic Type / Font Scaling), độ tương phản đạt WCAG AA và điều khiển thao tác hoàn toàn bằng giọng nói cho người học hạn chế thị giác hoặc bận tay.

---

## 10. Giả định, Phụ thuộc, Rủi ro & Câu hỏi Mở (Assumptions, Risks & Open Questions)

### 10.1. Giả định & Phụ thuộc (Assumptions & Dependencies)
- Người học giai đoạn đầu chủ yếu dùng điện thoại Android/iOS tầm trung đến cao cấp tại Việt Nam; máy Nhóm C dùng Chế độ Cloud.
- Phụ thuộc LiteRT / MediaPipe (runtime AI Offline chính cho cả Android & iOS) và ML Kit GenAI / AICore (adapter tăng tốc tùy chọn trên flagship Android) — đều được cô lập qua lớp `Engine` (`QĐ-04`).
- Phụ thuộc giấy phép riêng của từng mô hình trọng số mở (Gemma, Parakeet, Kokoro, PocketTTS, Phonon, wav2vec2) và `espeak-ng` (GPL); pháp chế xác nhận trước khi đóng gói (Phụ lục C).
- Phụ thuộc nhà cung cấp hạ tầng GPU cho Chế độ Cloud (chốt tại `M0`).
- Phụ thuộc giải pháp kiểm duyệt ảnh và văn bản (tự dựng hoặc bên thứ ba) trước khi mở `M4`.
- Cần thu và gán nhãn bộ dữ liệu người học tiếng Việt có chấp thuận ghi âm để hiệu chỉnh PAM (Phụ lục B).

### 10.2. Ma trận Rủi ro & Biện pháp Giảm thiểu (Risk Mitigation Matrix)

| Rủi ro tiềm ẩn | Mức độ | Tác động | Biện pháp kiểm soát trong thiết kế |
| :--- | :---: | :--- | :--- |
| **Thiết bị tầm trung không đủ sức chạy mô hình, trễ cao hoặc nóng máy** | Cao | Trải nghiệm chậm, bỏ ứng dụng | Danh sách thiết bị hỗ trợ sau `M0`, đánh giá thiết bị (`F-32`), mô hình nhẹ, Tiết kiệm pin (`F-31`), Chế độ Cloud |
| **Chất lượng tiếng Việt của ASR/TTS/VLM trên máy chưa đạt** | Cao | Dạy sai hoặc hiểu sai câu hỏi | Spike sớm với tiếng Việt tại `M0`; thay mô hình hoặc điều chỉnh danh sách mô hình mặc định trước khi xây `M1` |
| **Mô hình nhận diện sai hoặc bịa nghĩa** | Cao | Mất niềm tin, học sai từ | Nêu rõ mức tự tin (`F-11`), tự lưu tắt mặc định (`F-25`), nút thích/báo lỗi (`F-15`), bộ kiểm thử 500 ảnh trước phát hành |
| **Dung lượng gói mô hình lớn khiến người học bỏ ngang khi tải** | Trung bình | Tỷ lệ kích hoạt thấp | Tải qua Wi-Fi, tiếp tục khi gián đoạn (`EC-16`), Bản demo ngoại tuyến dùng ngay lúc chờ (`F-30`), lựa chọn Cloud |
| **Giấy phép mô hình khác giấy phép mã nguồn** | Trung bình | Rủi ro pháp lý khi phân phối | Rà soát từng giấy phép trước đóng gói; giữ `espeak-ng` ở phía máy chủ nếu cần (Phụ lục C) |
| **Phụ thuộc SDK còn mới (ML Kit GenAI, LiteRT)** | Trung bình | Tốn công sửa khi API thay đổi | Cô lập sau lớp `Engine` và lõi nghiệp vụ KMP tách biệt UI/runtime |
| **Bị coi là bản sao thuần túy của demo** | Trung bình | Khó giữ chân người học | Tập trung lớp học tập đầy đủ: lịch ôn thống nhất, bộ 7 minigame ảnh thật, tách `ObjectSticker` & sửa ảnh ngay trên Thẻ, pipeline ONNX speech cục bộ, PAM cho người Việt, Moments |
| **Nội dung vi phạm trên Moments, đặc biệt Moment công khai** | Cao | Hại người dùng, rủi ro pháp lý | Mặc định chỉ gửi trong Vòng, công khai cần hai phía chủ động bật, kiểm duyệt tự động trước hiển thị, bắt buộc làm mờ, báo cáo/chặn và khóa nhanh (`F-80`–`F-83`, `F-91`) |
| **Rủi ro tuân thủ độ tuổi & UGC trên Moments / Discover ở Wave 2** | Cao | Rủi ro pháp lý & duyệt cửa hàng | Tách bản Wave 1 không tài khoản (`WORDWAY_ENABLE_MOMENTS=false`); bản Wave 2 khai báo xếp hạng độ tuổi phi-trẻ-em 16+/17+ trên Google Play & App Store (`QĐ-02`, `ADR-0012`), không có tài khoản trẻ em, duy trì kiểm duyệt tự động + báo cáo/chặn + khóa tài khoản vi phạm (`P90 < 24h`) |
| **Discover bị lạm dụng phát tán nội dung rác/quảng cáo** | Trung bình | Giảm chất lượng gợi ý | Chỉ có Lưu & Báo cáo (`F-90`), chặn `ManualCard` khỏi Discover (`F-86`), kiểm duyệt tăng cường với Thẻ sửa tay (`F-91`), tự tạm khóa đăng công khai `24h` nếu vi phạm `>= 3 lần/24h` (`F-83`) |
| **Ảnh vô tình lộ khuôn mặt, biển số xe hoặc tọa độ GPS** | Cao | Lộ thông tin cá nhân | Xóa EXIF trên thiết bị (`F-22`, `F-36`, `F-82`), phát hiện & gợi ý làm mờ tự động, bắt buộc làm mờ với Moment công khai (`F-81`, `F-91`) |
| **PAM chấm thiếu công bằng với người học tiếng Việt** | Cao | Người học nản hoặc luyện sai | Bộ dữ liệu người học Việt, tiêu chí nhận mục 7.5, hiển thị theo Mức, nút báo lỗi (`F-70`), không làm tụt Mức thuộc (`F-69`) |
| **Chế độ Cloud gây hiểu nhầm vẫn riêng tư tuyệt đối hoặc lộ dữ liệu** | Cao | Mất niềm tin thương hiệu | Đồng ý rõ ràng (`F-34`, nêu rõ cả việc gửi lại ảnh cho câu nối tiếp), biểu tượng chế độ luôn hiển thị (`F-37`), máy chủ stateless xóa ngay sau từng lượt (`F-41`) |
| **Chi phí GPU Cloud tăng vượt dự kiến hoặc bị bot/script đốt hạn mức** | Cao | Lỗ vận hành, dịch vụ chậm | Bắt buộc **App Attestation** (`Play Integrity` / `App Attest`, `QĐ-05`), hạn mức ngày mặc định `20 asks + 30 PAM` (`F-40`), hàng đợi giới hạn `10 lượt/7 ngày` (`F-39`), đo chi phí thực từ `M0`/`M2`, cấu hình động qua Web Admin (`F-42`) |
| **Kết quả hoặc hiệu năng lệch giữa Offline/Cloud và giữa Android/iOS** | Trung bình | Trải nghiệm không đồng nhất giữa các nền tảng | Thống nhất runtime chính LiteRT/MediaPipe cho cả Android & iOS (`QĐ-04`), hợp đồng chung tại `contracts/`, bộ kiểm thử đo độ lệch chéo ngay từ `M0`/`M1` (`EC-34`) |
| **Giới hạn bộ nhớ tiến trình (Jetsam) trên iOS làm đóng ứng dụng khi tải/suy luận mô hình** | Cao | Trải nghiệm Offline trên iOS không ổn định | Tách riêng ngưỡng `DeviceTier` cho iOS theo hạn mức Jetsam thực đo ở `M0` (`F-33`), ưu tiên đề xuất Cloud cho máy dưới ngưỡng, ghi nhận sự cố theo `EC-18` |
| **Phạm vi bản `v1.0` thống nhất lớn và phát triển song song Android + iOS** | Cao | Tốn nhân sự UI native song song, nguy cơ trễ tiến độ | Chia 7 cột mốc `M0`–`M6` song song ngay từ đầu với cổng nghiệm thu rõ; chia sẻ toàn bộ domain + FSRS-5 + `WordwayCore` 5 module theo miền và `StateFlow` slice trong KMP `shared` (`QĐ-03`, `ADR-0008`); chuẩn hóa ưu tiên `P0/P1/P2` để chủ động lược `P1/P2` nếu cần |
| **Chi phí lưu trữ, băng thông và kiểm duyệt Moments tăng nhanh** | Trung bình | Lỗ vận hành | Không tải âm thanh người gửi (dùng TTS cục bộ), nén ảnh vuông, giới hạn Vòng bạn bè 20 người, vòng đời media `7 ngày` / `90 ngày` và xóa cứng trong `24 giờ` (`F-78`, `F-92`), theo dõi chi phí/MAU hằng tuần |
| **Điểm thưởng và chuỗi ngày tạo động cơ sai lệch** | Trung bình | Chơi vì điểm thay vì học | Giới hạn điểm thưởng ngày, không bảng xếp hạng, gắn kết quả chơi với Mức thuộc thực |
| **Widget bị OS hạn chế làm mới nền hoặc ứng dụng bị từ chối khi duyệt App Store** | Trung bình | Giảm trải nghiệm Moments hoặc trễ phát hành iOS | Cập nhật qua FCM/APNs WidgetKit push, lưu `moments_cache`, hướng dẫn cài đặt pin (`EC-39`); chuẩn bị sớm cơ chế báo cáo/chặn/xóa tài khoản và `Privacy Nutrition Labels` từ `M4` |

### 10.3. Câu hỏi mở (Open Questions)
1. Chất lượng tiếng Việt của ASR, TTS và mô hình đa phương thức trên thiết bị sau spike `M0` đã đạt ngưỡng chưa? Nếu một thành phần chưa đạt ở Offline, phương án thay thế là gì?
2. Thiết bị tối thiểu cần hỗ trợ là gì (Android: RAM/NPU/phiên bản OS; iOS: dòng chip/hạn mức Jetsam/phiên bản iOS)? Các ngưỡng `DeviceTier` ở `F-33` có khớp danh sách máy mục tiêu tại Việt Nam không?
3. Mô hình kinh doanh sau `v1.0`: quảng cáo, trả một lần hay đăng ký mở rộng hạn mức Cloud? *(Ràng buộc đã chốt: lõi học ở Chế độ Offline không bao giờ đặt sau tường phí.)*
4. Hạ tầng suy luận GPU cho Chế độ Cloud: chọn nhà cung cấp nào, ngân sách mỗi tháng ra sao, và PaaS (như Render) có phù hợp cho tầng API không?
5. Mô-đun PAM lượng tử hóa có chạy ổn định trên thiết bị ở Chế độ Offline không? (Chốt sau `M0`.)
6. Ai gán nhãn bộ dữ liệu giọng nói người học tiếng Việt (giáo viên tiếng Anh, chuyên gia ngữ âm) và ngân sách thu thập là bao nhiêu?
7. Azure Pronunciation Assessment có hỗ trợ `vi-VN` không, và có dùng làm mốc so sánh nội bộ trong giai đoạn hiệu chỉnh không?
8. Mức độ đồng nhất hành vi giữa Android App Widget và iOS WidgetKit (đặc biệt giới hạn ngân sách làm mới nền của WidgetKit) được chốt ở mức nào cho `v1.0`?
9. Kiểm duyệt tự động ảnh và văn bản cho Moments: tự dựng mô hình hay dùng dịch vụ bên thứ ba, ngân sách vận hành mỗi tháng là bao nhiêu (tính cả lưu lượng Discover)?
10. Có hợp tác với trường học hoặc trung tâm ngoại ngữ để chuẩn hóa bộ từ vựng/tình huống và kiểm định chất lượng nội dung không?

---

## 11. Lộ trình Triển khai & Cột mốc Bàn giao (Release Milestones)

### 11.1. Kế hoạch Cột mốc hướng tới `Wordway v1.0`
Toàn bộ sản phẩm được phát hành thống nhất dưới **một phiên bản duy nhất: `Wordway v1.0`**, phát triển **song song cả Android và iOS ngay từ `M0`** trên cùng lõi nghiệp vụ KMP (`QĐ-03`), tổ chức thi công qua **7 cột mốc tăng trưởng (`M0`–`M6`)**. Mỗi cột mốc bàn giao lát cắt chạy hoàn chỉnh trên cả hai nền tảng và phải vượt qua tiêu chí hoàn thành (Exit Gate) trước khi sang cột mốc tiếp theo.

```mermaid
flowchart LR
  M0["M0\nSpike kỹ thuật\nAndroid & iOS (2–3 tuần)"] --> M1["M1\nLõi Offline\nAndroid & iOS (6–7 tuần)"]
  M1 --> M2["M2\nCloud &\nĐa ngôn ngữ (4–5 tuần)"]
  M2 --> M3["M3\nTiến độ, Minigame\n& PAM (5–6 tuần)"]
  M3 --> M4["M4\nMoments trực tiếp\n& An toàn (5–6 tuần)"]
  M4 --> M5["M5\nDiscover &\nMoment công khai (3–4 tuần)"]
  M5 --> M6["M6\nBeta tổng thể &\nPhát hành v1.0 (4 tuần)"]
```

| Cột mốc | Thời lượng dự kiến | Phạm vi bàn giao trọng tâm (Android & iOS song song) | Tiêu chí hoàn thành (Exit Gate) |
| :--- | :---: | :--- | :--- |
| **M0: Spike kỹ thuật & Chốt nền tảng** | `2–3 tuần` | Dựng khung Monorepo (`mobile/`, `server/`, `inference/`, `contracts/` — `ADR-0005`); chạy pipeline **LiteRT/MediaPipe** song song trên 5–8 máy mục tiêu gồm Android tầm trung/flagship và iOS; đo độ trễ, pin, nhiệt, hạn mức Jetsam iOS, chất lượng tiếng Việt, ASR offline cho 5 ngôn ngữ đích (`F-54`) và độ lệch Android ↔ iOS; thử PAM (trên máy & máy chủ); đo độ trễ/chi phí GPU Cloud; kiểm tra TTS trên máy Nhóm C. | Chốt danh sách thiết bị & ngưỡng `DeviceTier` riêng cho Android và iOS (`F-33`), chiến lược ASR dự phòng theo từng ngôn ngữ đích, quyết định PAM trên máy ở Offline, nhà cung cấp GPU Cloud, phương án TTS ở Cloud, kế hoạch thu bộ dữ liệu người học Việt; cập nhật mục tiêu Mục 9. |
| **M1: Lõi Học Offline (Android & iOS)** | `6–7 tuần` | Lõi KMP `shared` (`Card` dedup `EC-11`, **FSRS-5** thuần Kotlin với trọng số nguồn `Recall`, `Mastery`, `Streak`, `SQLDelight`, `WordwayCore` 5 module theo miền + `StateFlow` slice qua SKIE) và `LocalEngine` (LiteRT/MediaPipe + tùy chọn AICore + ONNX speech `ADR-0013`); giao diện Jetpack Compose & SwiftUI cho `EPIC-01`, `EPIC-02` (nén ảnh `<= 1080 px` + xoay vòng ảnh + đổi ảnh & tách nhãn dán), `EPIC-03` phần gói mô hình, đánh giá thiết bị và Bản demo (`F-27`–`F-33`). | 100% luồng hỏi-đáp-lưu-ôn chạy khi tắt mạng trên cả Android và iOS; hợp đồng `contracts/` kiểm chứng đạt trên CI; `AC-01.1`–`AC-01.3`, `AC-02.x`, `AC-03.3` đạt trên hai nền tảng; toàn bộ `EC` mức `P0` của EPIC-01, EPIC-02 và tải gói đạt kiểm thử. |
| **M2: Chế độ Cloud & Đa ngôn ngữ** | `4–5 tuần` | `CloudEngine` dùng chung trong KMP `shared` và Module Cloud stateless (`/api/cloud/v1`), bắt buộc **Play Integrity / App Attest** (`QĐ-05`), hàng đợi suy luận GPU, màn đồng ý (`F-34`), hàng đợi `QueuedAsk` (`<= 10 lượt / 7 ngày`, `F-39`), **Web Admin nội bộ tối giản** cho `ADMIN` (`F-42`); mở rộng 5 ngôn ngữ đích (`F-29`) trên cả Android và iOS. | `AC-03.1`, `AC-03.2` đạt trên cả hai nền tảng; độ trễ Cloud `P90 < 6 giây`, tỷ lệ thành công `>= 99%`; xác minh kỹ thuật máy chủ stateless không lưu ảnh/âm thanh (`F-41`) và chặn được request thiếu Attestation; `EC-21`–`EC-27` đạt kiểm thử. |
| **M3: Tiến độ, Minigame & Chấm Phát âm** | `5–6 tuần` | Hoàn thiện `EPIC-04` (Tiến độ, Chuỗi ngày học, `EC-28`), `EPIC-05` (bộ Minigame `P0`/`P1`, hiển thị hạn mức Cloud cho `F-58`, hạ cấp ASR cho `F-54`, `EC-29`), `EPIC-06` (PAM tiếng Anh hiệu chỉnh trên dữ liệu người học Việt, giữ Offline thuần khiết, `EC-30`–`EC-35`) đồng thời trên Android và iOS. Chạy **beta nội bộ lõi học** qua Google Play Internal Testing & TestFlight. | `AC-04.x`, `AC-05.x`, `AC-06.x` đạt trên cả Android và iOS; PAM đạt tiêu chí nhận ở mục 7.5 (`Pearson/Spearman >= 0,6`, báo sai `<= 10%`); chấm phát âm chỉ bật cho tiếng Anh; đo xong độ lệch chéo Offline/Cloud & Android/iOS (`EC-34`). |
| **M4: Moments Trực tiếp & Hệ thống Kiểm duyệt** | `5–6 tuần` | Module Moments (`/api/moments/v1`), Tài khoản tùy chọn đăng nhập/tạo mới thống nhất một bước (**Email OTP / Google / Apple**, không SMS OTP, `ADR-0012`), quan hệ bạn bè đối xứng `friendships`, gửi/nhận/lưu/thu hồi Moment trực tiếp (chỉ ảnh vuông, phát âm TTS trên máy người nhận, TTL `7d`, dọn media `24h`), **Android App Widget (FCM)** và **iOS WidgetKit (APNs)**, làm mờ tự động gợi ý (ML Kit & Vision), kiểm duyệt tự động & **Web Moderation nội bộ tối giản** cho `MODERATOR` (`EPIC-07`, `F-71`–`F-85`, `EC-36`–`EC-40`). | `AC-07.x` đạt trên cả Android và iOS; toàn bộ yêu cầu an toàn `F-80`–`F-85` hoàn tất; Moment trực tiếp cập nhật lên widget trong `<= 10 giây` (trong giới hạn OS, `EC-39`); quy trình xử lý báo cáo `P90 < 24 giờ` vận hành thử đạt; hoàn tất bộ tiêu chuẩn App Store Review cho UGC (Guideline 1.2), Guideline 4.8 và xếp hạng độ tuổi phi-trẻ-em 16+/17+ ở Wave 2. |
| **M5: Discover & Moment Công khai** | `3–4 tuần` | Hoàn thiện `EPIC-08` trên cả Android và iOS: công tắc Moment công khai tách biệt (chặn `ManualCard`, lọc tăng cường với Thẻ sửa tay), bắt buộc làm mờ tự động khuôn mặt/biển số trên thiết bị, Discover tải lô `50` mục + xếp hạng cục bộ trong KMP `shared` (`seen_moment_ids`), bộ mẫu chính chủ **20–30 thẻ *"Từ Wordway"*** cho mỗi ngôn ngữ đích, vòng đời công khai `90 ngày` không có lượt lưu (`F-86`–`F-92`, `EC-41`–`EC-42`). | `AC-08.x` đạt trên cả Android và iOS; xác minh Bộ sưu tập không rời thiết bị khi gọi Discover (`AC-08.2`); hoàn tất rà soát pháp lý cho chia sẻ công khai. |
| **M6: Beta Tổng thể & Phát hành `Wordway v1.0`** | `4 tuần` | Beta kín 200–500 người học trên Android & iOS (kích hoạt mở dần trong beta: Lõi học → Moments trực tiếp theo vòng bạn bè nhỏ → Discover); kiểm thử hồi quy toàn diện, chịu tải GPU & đo chi phí thực tế; hoàn tất pháp lý, khai báo quyền riêng tư cửa hàng (`Privacy Nutrition Labels` / `Data Safety`) và phát hành chính thức **Wordway v1.0** đồng thời trên Google Play & App Store. | Độ trễ Offline `P90 < 5 giây`, Cloud `>= 99%` thành công, phiên không treo `>= 99%` trên cả hai nền tảng; 100% ca kiểm thử `P0` (`EC-01`–`EC-42`) đạt; chi phí Cloud/lưu trữ/kiểm duyệt trong ngân sách; hoàn tất rà soát Phụ lục C và vượt duyệt Google Play & App Store. |

#### Ma trận Ánh xạ Epic → Cột mốc (`Epic-to-Milestone Mapping` — Song song Android & iOS)

| Phân hệ (Epic) | M0 | M1 | M2 | M3 | M4 | M5 | M6 (GA v1.0) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **EPIC-01**: Thu nhận, Hỏi đáp & TTS | Spike (A+i) | `F-01`–`F-13`, `F-15`–`F-20` | — | — | — | — | Beta & GA |
| **EPIC-02**: Thẻ, Bộ sưu tập & Ôn tập | — | Toàn bộ (`F-21`–`F-26`) | — | — | — | — | Beta & GA |
| **EPIC-03**: Mô hình, Cloud & Vận hành | Spike (A+i) | Gói mô hình, Demo & Track Việt–Anh (`F-27`–`F-33`) | Cloud, Admin & mở rộng 5 ngôn ngữ (`F-29`, `F-34`–`F-42`) | — | — | — | Beta & GA |
| **EPIC-04**: Trang Tiến độ Học | — | — | — | Toàn bộ (`F-43`–`F-51`) | — | — | Beta & GA |
| **EPIC-05**: Minigame | — | — | — | Toàn bộ (`F-52`–`F-60`) | — | — | Beta & GA |
| **EPIC-06**: Chấm điểm Phát âm | Spike (A+i) | — | — | Toàn bộ (`F-61`–`F-70`) | — | — | Beta & GA |
| **EPIC-07**: Moments Trực tiếp & An toàn | — | — | — | — | Toàn bộ (`F-71`–`F-85`, App Widget & WidgetKit) | — | Beta & GA |
| **EPIC-08**: Discover & Moment Công khai | — | — | — | — | — | Toàn bộ (`F-86`–`F-92`) | Beta & GA |

*Ghi chú: Mọi cột mốc từ `M0` đến `M6` đều bàn giao đồng thời cho cả Android và iOS (`A+i`). Các mục ưu tiên `P2` trong từng Epic (`F-06`, `F-26`, `F-49`–`F-51`, `F-59`–`F-60`, `F-70`) là tùy chọn mở rộng theo quy ước mục 6.2 — được triển khai tại cột mốc tương ứng nếu dư nguồn lực hoặc chuyển sang chu kỳ sau `v1.0`.*

### 11.2. Hướng phát triển sau `v1.0`
Các hạng mục nằm ngoài phạm vi phát hành `Wordway v1.0`, được kiến trúc sẵn nền tảng để mở rộng ở các chu kỳ tiếp theo:
- **Rảnh tay trên kính thông minh Android XR**: Kết nối điện thoại với kính qua Jetpack Projected (camera + micro + loa), đọc chữ trong môi trường rộng dựa trên giao diện ưu tiên âm thanh và lớp `Engine` hiện có.
- **Đồng bộ Thẻ giữa nhiều thiết bị mã hóa đầu cuối (E2EE Sync)**: Cho phép người học đồng bộ Bộ sưu tập và lịch ôn giữa nhiều máy một cách tùy chọn với cơ chế quản lý khóa/xác thực riêng không phá vỡ nguyên tắc lõi học không cần Tài khoản.
- **Mở rộng chấm phát âm sang ngôn ngữ khác**: Thu thập dữ liệu và hiệu chỉnh PAM cho Nhật, Hàn, Trung, Pháp và tiếng Việt (xử lý thanh điệu).

---

## Phụ lục A. So sánh Wordway và XR Language Teacher

| Khía cạnh | XR Language Teacher (Google AI Edge Gallery) | Wordway (`v1.0`) |
| :--- | :--- | :--- |
| Bản chất | Bản demo tham chiếu mã nguồn mở cho nhà phát triển | Sản phẩm hoàn chỉnh cho người học cuối |
| Luồng cốt lõi | Camera + câu hỏi bằng giọng nói → phản hồi song ngữ + thẻ từ vựng | Giữ nguyên luồng này với 3 kiểu hỏi `Chụp/Nói/Nhập`, quả cầu chấm 3D & gói giọng nói ONNX cục bộ (`ADR-0013`) |
| Lưu và ôn tập | Không phải trọng tâm | Bộ sưu tập, lịch ôn ngắt quãng thống nhất, nhóm theo Chuyến đi & Chủ đề |
| Ngôn ngữ | Theo khả năng mô hình trong demo | Tối ưu cho người học Việt: Anh (ưu tiên), Nhật, Hàn, Trung, Pháp |
| Quản lý mô hình | Dành cho nhà phát triển | Tải, tạm dừng, tiếp tục, kiểm tra checksum, xóa thân thiện + Bản demo lúc chờ |
| Độ khó theo trình độ | Không nêu | Điều chỉnh giải thích & ví dụ theo `A1`–`C1` |
| Nền tảng | Android, đã chạm tới kính qua Jetpack Projected | Android & iOS (lõi KMP dùng chung); kính Android XR sau `v1.0` |
| Thương hiệu & giấy phép | Google | Thương hiệu độc lập, tuân thủ Apache 2.0 và giấy phép từng mô hình |
| Tiến độ học | Không có trong mô tả công khai | Trang tiến độ cục bộ, chuỗi ngày học, bản đồ nhiệt, huy hiệu |
| Minigame | Không có trong mô tả công khai | Bộ minigame dùng chính Ảnh thật của người học |
| Moments & Discover | Không có trong mô tả công khai | Gửi/lưu Thẻ trực tiếp lên widget Vòng bạn bè và khám phá công khai qua Discover |
| Chấm điểm phát âm | Không có trong mô tả công khai | Mô-đun PAM riêng ở mức âm vị tách khỏi ASR, hiệu chỉnh cho người học Việt |
| Chế độ xử lý | Chỉ chạy cục bộ | Kiến trúc lai: Offline cho máy mạnh, Cloud tùy chọn (opt-in) cho máy yếu |

Thông tin về XR Language Teacher dựa trên các nguồn công khai ở Phụ lục D và cần đối chiếu với mã nguồn chính thức trước khi triển khai `M0`.

## Phụ lục B. Phương án Chấm phát âm & Dữ liệu Hiệu chỉnh

GOP (Goodness of Pronunciation) là điểm tính từ xác suất hậu nghiệm của mô hình âm học cho từng âm vị. Theo bài tổng quan về đánh giá phát âm tự động, GOP không cần biết tiếng mẹ đẻ của người học và tính toán hiệu quả, nhưng thiếu thông tin ngữ cảnh và khó chỉ ra loại lỗi. Tài liệu Azure cũng mô tả đánh giá phát âm chạy trên một phiên bản mô hình riêng, khác với nhận dạng giọng nói chuẩn.

| Lựa chọn | Cách hoạt động | Chạy ở đâu | Giấy phép, điều kiện | Nhận xét |
| :--- | :--- | :--- | :--- | :--- |
| **OpenPronounce** (thư viện Python) | wav2vec2 nhận dạng âm vị (`facebook/wav2vec2-lv-60-espeak-cv-ft`); câu mẫu đổi thành âm vị bằng `espeak-ng` rồi căn chỉnh bằng khoảng cách chỉnh sửa; so embedding với âm thanh mẫu bằng DTW. Điểm = `0,3 × acoustic + 0,4 × (1 − PER) + 0,3 × (1 − WER)` | Máy chủ (hai mô hình ~1,2 GB mỗi cái; hỗ trợ GPU) | Thư viện MIT; mô hình Apache-2.0; `espeak-ng` GPL | Điểm xuất phát cho Chế độ Cloud và dựng bộ kiểm thử. Chỉ tiếng Anh được hiệu chỉnh. Tác giả báo Spearman `0,65` trên speechocean762 (cần tự đo lại) |
| **wav2vec2 nhận dạng âm vị đa ngôn ngữ** | Tinh chỉnh trên Common Voice để xuất chuỗi nhãn âm vị; dùng làm khối (3) | Máy chủ; chạy trên máy cần lượng tử hóa và đo thử | Apache-2.0 | Trang mô hình không nêu số tham số và danh sách ngôn ngữ; cần xác nhận âm vị khi mở rộng |
| **GOPT** (Multi-level GOP Transformer) | Đặc trưng GOP đưa vào Transformer chấm nhiều khía cạnh (chính xác, trôi chảy, ngữ điệu, đầy đủ) ở nhiều mức, huấn luyện trên speechocean762 | Máy chủ (cần mô hình âm học và đặc trưng GOP) | Chưa xác minh giấy phép | Chính xác hơn công thức tay nhưng cần dữ liệu có nhãn; phải huấn luyện lại cho người học Việt |
| **Azure AI Speech, Pronunciation Assessment** | Dịch vụ đám mây trả điểm chính xác (âm vị, từ), trôi chảy, đầy đủ, ngữ điệu và loại lỗi; một số tính năng chỉ có ở `en-US` | Đám mây Microsoft | Trả phí, âm thanh gửi ra ngoài; 33 locale, chưa xác nhận `vi-VN` | Mốc so sánh nội bộ khi hiệu chỉnh hoặc dự phòng có đồng ý; không làm mặc định vì cam kết riêng tư |
| **Mô hình chấm nhỏ trên máy** (CTC nhỏ, căn chỉnh cưỡng bức, GOP) | Bài viết của nhà cung cấp mô tả mô hình ~17 MB (INT4), độ trễ `p50` 257 ms | Trên máy (chưa kiểm chứng) | Không rõ mã nguồn mở | Số liệu tự công bố; chỉ là hướng cần spike ở `M0` |
| **ASR kiểm tra nhận từ** (Parakeet, ML Kit) | Kiểm tra bản chép lời có khớp Từ tham chiếu không | Trên máy | Theo từng mô hình | Chỉ là `WordCheck`, không phải chấm phát âm; dùng dự phòng và dán nhãn rõ (`EC-31`) |

**Tham chiếu học thuật**: Các mô hình trên speechocean762 được một bài tổng hợp báo cáo tương quan khoảng `0,6`–`0,7` cho âm vị/từ và khoảng `0,74` cho câu; cần đối chiếu bài gốc.

**Dữ liệu hiệu chỉnh**: `speechocean762` (5.000 câu, 250 người nói gồm trẻ em và người lớn; metadata ghi Apache-2.0, dùng được cho mục đích thương mại) hữu ích để thử nghiệm và đối chiếu, nhưng người nói có tiếng mẹ đẻ là tiếng Quan Thoại nên lỗi điển hình khác người học Việt. Wordway cần thu bộ dữ liệu riêng: bắt đầu với 30–50 người học Việt, mỗi người đọc ~100 từ/câu, mỗi mẫu có 2–3 người chấm và có chấp thuận ghi âm bằng văn bản. Bộ dữ liệu này cũng giúp xác nhận lỗi đặc trưng của người học Việt (như phụ âm cuối, cặp nguyên âm `/ɪ/`–`/iː/` và cặp `/θ/`–`/ð/`) để viết phản hồi cụ thể ở bước (6) của PAM.

## Phụ lục C. Pháp lý & Giấy phép

**Chung**
- Mã nguồn tham chiếu của Google AI Edge Gallery dùng Apache 2.0: được dùng lại và sửa đổi, nhưng phải giữ thông báo bản quyền và giấy phép, ghi chú thay đổi, và không dùng tên hay logo Google để gợi ý bảo trợ.
- Giấy phép kho mã không mặc nhiên áp dụng cho mô hình trọng số mở; mỗi mô hình (Gemma, Parakeet, Kokoro, PocketTTS, Phonon và các mô hình khác) có điều khoản riêng, cần pháp chế xác nhận trước đóng gói.
- Ảnh chụp có thể chứa người hoặc thông tin cá nhân: lưu cục bộ theo mặc định, có chính sách xóa rõ ràng, tuân thủ quy định bảo vệ dữ liệu cá nhân tại thị trường phát hành.
- Nội dung do AI sinh có thể sai; cần tuyên bố miễn trừ rõ trong ứng dụng và điều khoản sử dụng.
- Tên **"Wordway"** cần kiểm tra khả năng đăng ký nhãn hiệu và trùng tên trên Google Play / App Store trước khi phát hành.

**Moments & Discover**
- Chia sẻ ảnh giữa người dùng tại Việt Nam và thị trường khác có thể chịu quy định riêng về xác thực tài khoản, gỡ nội dung vi phạm và lưu trữ dữ liệu; cần tư vấn pháp lý từng thị trường trước khi mở beta `M4`/`M6`.
- Điều khoản sử dụng phải nêu rõ quyền xử lý của Wordway đối với ảnh người dùng gửi, quy trình gỡ nội dung theo yêu cầu và kênh báo cáo vi phạm; nêu rõ Moment công khai có thể được người lạ lưu về và việc rút lại Moment không xóa Thẻ người khác đã lưu.
- Theo `ADR-0012` (`QĐ-02`), bản Wave 1 (`WORDWAY_ENABLE_MOMENTS=false`) không có tài khoản hay tính năng xã hội; bản Wave 2 (`WORDWAY_ENABLE_MOMENTS=true`) bỏ cổng nhập ngày sinh trong ứng dụng để dùng xác thực thống nhất một bước và khai báo xếp hạng độ tuổi phi-trẻ-em **16+/17+** trên Google Play & App Store (không xây dựng tài khoản trẻ em hay luồng đồng ý phụ huynh), đồng thời duy trì đầy đủ kiểm duyệt UGC, báo cáo/chặn (`F-80`–`F-85`) và rà soát tuân thủ Nghị định 13/2023 cùng pháp chế trước khi mở Wave 2.
- Dịch vụ lưu ảnh và kiểm duyệt của bên thứ ba cần rà soát vị trí lưu trữ dữ liệu và thỏa thuận xử lý dữ liệu (DPA).

**Chế độ Cloud và chấm phát âm**
- Ở Chế độ Cloud, ảnh và giọng nói là dữ liệu cá nhân gửi lên máy chủ: cần đồng ý rõ ràng (`F-34`), chính sách xóa tức thời (`F-41`), quy định nơi đặt máy chủ và tư vấn pháp lý từng thị trường.
- Dữ liệu giọng nói dùng hiệu chỉnh PAM cần chấp thuận ghi âm bằng văn bản, nêu rõ mục đích, thời hạn lưu và quyền rút lại; người chưa thành niên cần sự đồng ý của người giám hộ.
- Thành phần PAM có giấy phép khác nhau: OpenPronounce (MIT), `wav2vec2-lv-60-espeak-cv-ft` (Apache-2.0), `speechocean762` (Apache-2.0, thương mại được). `espeak-ng` dùng GPL (GPLv3), có thể ràng buộc phân phối nếu đóng gói vào ứng dụng di động; cần pháp chế xác nhận hoặc chỉ chạy phía máy chủ. Mọi giấy phép phải kiểm chứng lại trên nguồn gốc trước khi đóng gói.
- Azure Pronunciation Assessment (nếu dùng làm mốc so sánh hoặc dự phòng) gửi âm thanh ra bên thứ ba; chỉ dùng khi có thỏa thuận xử lý dữ liệu và đồng ý của người học.
- Kết quả chấm phát âm do máy phán đoán và có thể sai; ứng dụng phải ghi rõ đây là gợi ý luyện tập, không phải đánh giá năng lực chính thức.

## Phụ lục D. Nguồn Tham chiếu

- AlphaSignal, "Google Brings On-Device Voice to AI Edge Gallery With 100ms Startup" (10/11/2026), tóm tắt bài đăng gốc trên Google Developers Blog về ASR và TTS trên thiết bị trong Google AI Edge Gallery.
- Android Developers Summit, "Building audio-first experiences for intelligent eyewear with Gemini Nano 4": XR Language Teacher mã nguồn mở trong Google AI Edge Gallery, Jetpack Projected (alpha) và quy trình xử lý hai lượt.
- Kho mã Google AI Edge Gallery trên GitHub (Apache 2.0) và gói mô hình LiteRT Community trên Hugging Face.
- Microsoft Learn, "Use pronunciation assessment" (Azure AI Speech): https://learn.microsoft.com/en-ca/azure/ai-services/speech-service/how-to-pronunciation-assessment và trang language support của Speech service.
- OpenPronounce (GitHub, MIT): https://github.com/Ronald-TR/OpenPronounce
- Hugging Face, `facebook/wav2vec2-lv-60-espeak-cv-ft` (Apache-2.0): https://huggingface.co/facebook/wav2vec2-lv-60-espeak-cv-ft
- Hugging Face, bộ dữ liệu speechocean762: https://huggingface.co/datasets/mispeech/speechocean762
- Gong và cộng sự, "Transformer-Based Multi-Aspect Multi-Granularity Non-Native English Speaker Pronunciation Assessment" (GOPT), arXiv 2205.03432: https://arxiv.org/abs/2205.03432
- Shekar và cộng sự, Interspeech 2023, "Assessment of Non-Native Speech Intelligibility using Wav2vec2-based Mispronunciation Detection and Multi-level Goodness of Pronunciation Transformer": https://www.isca-archive.org/interspeech_2023/shekar23b_interspeech.html
- "Automatic Pronunciation Assessment – A Review", arXiv 2310.13974: https://arxiv.org/pdf/2310.13974
- Wikipedia, "eSpeak" (GPL): https://en.wikipedia.org/wiki/ESpeak
- Bài viết dev.to về mô hình chấm phát âm 17 MB: https://dev.to/fabiosuizu/17mb-vs-12gb-how-a-tiny-model-beats-human-experts-at-pronunciation-scoring-5588 (nguồn nhà cung cấp, chưa kiểm chứng độc lập).

**Chưa xác minh khi soạn tài liệu**: Azure Pronunciation Assessment có hỗ trợ `vi-VN` hay không; giấy phép mã nguồn của GOPT và của mô hình chấm 17 MB; hiệu năng (bộ nhớ, độ trễ, pin) của các mô hình chấm phát âm trên điện thoại; số liệu về mô hình 17 MB và GOPT lấy từ bài viết bên thứ ba; nhà cung cấp hạ tầng GPU cho Chế độ Cloud.
