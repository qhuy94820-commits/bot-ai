# Phlynh Autonomous Auto Builder (Fabric 1.21.11, client side)

Trạng thái: **chưa biên dịch và chưa chạy trong game** (môi trường tạo gói không tải được Minecraft/Yarn). Phần Java thuần
(đọc NBT, giải bit-pack palette, khóa sắp xếp, tính góc ngắm) đã được kiểm bằng `tools/selftest/run.sh`.

## Cách dùng gói này

**A. Gộp vào repo client hiện có** (khuyên dùng): chép `src/main/java/phlynh` vào repo, thêm entrypoint vào `fabric.mod.json`
(hoặc gọi `phlynh.autobuilder.AutoBuilderMod.init()` từ initializer client sẵn có). Dùng `build.gradle` của repo bạn.
Nếu package khác `phlynh.autobuilder` thì đổi tên package và import. Nếu repo dùng Mojang mappings thì phải đổi tên API cả bộ.

**B. Dự án độc lập**: điền 4 giá trị `FILL` trong `gradle.properties` (lấy ở https://fabricmc.net/develop cho 1.21.11),
chép Gradle wrapper từ repo của bạn (hoặc `gradle wrapper`), rồi `./gradlew build` -> `build/libs/phlynh-autobuilder-0.1.0.jar`
bỏ vào `mods/`. Cần Java 21 và Fabric API. Baritone không bắt buộc nhưng cần cho tự di chuyển.

## Lệnh (`/ab ...`)

`load <file> [x y z]`, `loadfresh <file> [x y z]`, `clone dx dy dz count`, `start`, `extras`, `pause`, `resume`, `stop`,
`save`, `materials`, `skipped`, `status`, `reload`, `ai on|off`.
Schematic được tìm trong `<game>/schematics/` (thư mục của Litematica) rồi `config/phlynh-autobuilder/schematics/`.
Cấu hình: `config/phlynh-autobuilder/config.json` (tạo tự động). Checkpoint: `config/phlynh-autobuilder/checkpoints/`.

Nối vào menu phím G của client: `Builder.get().start()`, `pause()`, `resume()`, `stop()`.

## Làm được

- Planner: zone/layer streaming, 4 pha (nền, logistics, redstone, chất lỏng), lõi trước vỏ sau, clone module, báo vật liệu.
- Đặt block: reach sphere, hướng block do chính `Block.getPlacementState` của game xác nhận (xoay ngắm 1 tick trước khi click),
  giới hạn tốc độ, kiểm lại sau vài tick theo ping, retry rồi skip kèm lý do, quét lại cuối mỗi unit.
- Supervisor: luật cục bộ chống lặp vòng, tùy chọn gọi API từ xa (tắt mặc định, cần `aiModel` và biến môi trường khóa).
- Logistics: lập chỉ mục rương/thùng/shulker đã đặt, lấy theo lô, mở shulker trong túi (đặt cạnh người, lấy, phá, nhặt lại).
- Extras (chạy sau khi xong block): điền item vào hopper/dropper/dispenser, minecart, armor stand, nguồn nước/lava (xô),
  thuyền. Tự chọn công cụ khi phá block.
- Checkpoint đa phiên, ghi nguyên tử, ghi file ở luồng nền.

## Chưa xác nhận / giới hạn

- **Giao thức hitVec Easy Place (Accurate Block Placement)**: UNKNOWN. Chưa có nguồn xác thực về layout bit nên
  `EasyPlaceCodec.forVersion` trả `null` và builder dùng solver vanilla. Muốn lấp: giải mã `PlacementHandler` trong jar
  Litematica đang dùng (phía mã hóa) và phía giải mã của server, rồi viết codec cho đúng phiên bản.
- Layout `.litematic` (bit-pack, thứ tự index, góc min khi Size âm) và vị trí entity/tile entity là kiến thức của tác giả,
  chưa kiểm với file thật. Entity lấy gốc là `Position` của region.
- Extras: armor stand chỉ đặt đúng ô và hướng, không chép tư thế/đồ; nước/lava chỉ nguồn, mỗi nguồn tốn một xô đầy;
  nước chảy, piston head, entity loại khác bị bỏ qua. Item cho extras không nằm trong báo cáo vật liệu và không tự restock.
- Mover dùng lệnh chat Baritone (`#goto`); mod id mặc định `baritone` (đổi `baritoneModId` nếu khác).
  Baritone có thể tự phá/đặt block khi đi, chỉnh `allowBreak`/`allowPlace` của nó trước.
- Bốn API ít chắc nhất cần xem khi biên dịch lần đầu: `PlayerInventory.getSelectedSlot/setSelectedSlot`,
  `ItemPlacementContext(player, hand, stack, hit)`, `ClientPlayNetworkHandler.sendChatMessage(String)`, `ActionResult.isAccepted()`.
  Mã mới của extras/shulker thêm: `ClientPlayerInteractionManager.interactItem`, `ItemStack.getMiningSpeedMultiplier`,
  `World.getOtherEntities`, `FluidState.isStill`.

## Kiểm tra trước tiên

1. `tools/selftest/run.sh` (không cần Minecraft).
2. Nạp schematic nhỏ đã biết số block, so dòng `plan ready` với Litematica.
3. Creative, world thử: stair, repeater, piston, observer, hopper, cửa, giường; rồi `/ab extras`.
4. Survival: một rương và một shulker gần đó để thử restock.
