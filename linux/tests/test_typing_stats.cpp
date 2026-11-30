// 输入统计单测：按键累加、改错识别、速度与字数计算、等级门槛、磁盘读写与多日合并。
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>

#include "core/paths.h"
#include "core/typing_stats.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

}  // namespace

int main() {
  std::string currentDay = "2026-11-16";
  zg::TypingStatsSession session([&currentDay]() { return currentDay; });

  // 按键与改错：按 n -> 退格 -> 按 m 记一次 N -> M 改错
  session.key("n", 1000, zg::StatsKeyKind::Letter);
  session.key("⌫", 1200, zg::StatsKeyKind::Delete);
  session.key("m", 1500, zg::StatsKeyKind::Letter);
  session.key("i", 1800, zg::StatsKeyKind::Letter);
  session.key("空格", 2000, zg::StatsKeyKind::Other);
  session.commit("米", 2000, true, true);

  // 停顿超过 2000ms 按 2000ms 封顶累加
  session.key("z", 6000, zg::StatsKeyKind::Letter);
  session.key("g", 6500, zg::StatsKeyKind::Letter);
  session.key("空格", 7000, zg::StatsKeyKind::Other);
  session.commit("晢珖", 7000, true, true);

  // 超过 24 字的长文本视为粘贴，不计入打字统计
  session.commit("这是一段超过二十四个汉字的粘贴文本不应当被算作打字输入统计", 7200,
                 true, true);

  const auto batches = session.drain();
  check("drain 出一批", batches.size() == 1);
  const zg::TypingStats &day = batches.front();
  check("日期正确", day.date == "2026-11-16");
  check("上屏字数为 3（米 + 晢珖）", day.committed == 3);
  check("上屏次数为 2", day.commits == 2);
  check("按键次数为 8", day.keystrokes == 8);
  check("退格次数为 1", day.deletes == 1);
  // 1000->1200(200) + 1200->1500(300) + 1500->1800(300) + 1800->2000(200) +
  // 2000->6000(cap 2000) + 6000->6500(500) + 6500->7000(500) = 4000ms (<5000ms)
  check("有效时长 4000ms", day.typingMs == 4000);
  check("时长不足 5s 速度为 0", day.charsPerMinute() == 0);
  check("识别出一次 N->M 改错",
        day.typos.count(zg::KeyPair{"N", "M"}) == 1 &&
            day.typos.at(zg::KeyPair{"N", "M"}) == 1);
  check("词频收录米与晢珖",
        day.wordCounts.at("米") == 1 && day.wordCounts.at("晢珖") == 1);

  // 再补 2 秒打字时长验证每分钟速度计算：总时长 6000ms，总字数 6 -> 60 字/分
  zg::TypingStats more;
  more.date = "2026-11-16";
  more.committed = 3;
  more.commits = 1;
  more.keystrokes = 4;
  more.typingMs = 2000;
  const zg::TypingStats combined = day.plus(more);
  check("合并后 60 字/分", combined.charsPerMinute() == 60);
  check("平均每次上屏 2.0 字", combined.charsPerCommit() == 2.0);

  // 文件仓库读写与多日累计
  const std::filesystem::path tempPath =
      std::filesystem::temp_directory_path() / "zg-stats-test";
  std::error_code ec;
  std::filesystem::remove_all(tempPath, ec);
  const bool created = std::filesystem::create_directories(tempPath, ec);
  check("建临时目录", created && std::filesystem::is_directory(tempPath, ec));
  if (created) {
    zg::TypingStatsRepository repo(zg::pathToUtf8(tempPath));
    check("写入第一天", repo.merge(day, "B650M AORUS ELITE AX ICE", "win-11223344"));
    check("累加同一天", repo.merge(more, "B650M AORUS ELITE AX ICE", "win-11223344"));
    zg::TypingStats day2;
    day2.date = "2026-11-17";
    day2.committed = 800;
    day2.keystrokes = 2400;
    day2.typingMs = 600000;
    check("写入第二天", repo.merge(day2, "Xiaomi 18 Fold", "android-aabbccdd"));

    const auto loaded1 = repo.read("2026-11-16");
    check("读回第一天字数", loaded1.committed == 6);
    check("读回第一天速度", loaded1.charsPerMinute() == 60);
    check("读回第一天改错", loaded1.topTypos().size() == 1);
    check("读回第一天按设备统计",
          loaded1.devices.count("B650M AORUS ELITE AX ICE") == 1 &&
              loaded1.devices.at("B650M AORUS ELITE AX ICE").committed == 6 &&
              loaded1.devices.at("B650M AORUS ELITE AX ICE").deviceId == "win-11223344" &&
              loaded1.devices.at("B650M AORUS ELITE AX ICE").charsPerMinute() == 60);
    // 同一天若以新名字 + 同 deviceId 再次 merge，应自动折叠为新名字而不产生两条设备
    zg::TypingStats extra;
    extra.date = "2026-11-16";
    extra.committed = 2;
    extra.keystrokes = 4;
    extra.typingMs = 2000;
    check("同 deviceId 改名合并", repo.merge(extra, "我的电脑", "win-11223344"));
    const auto folded = repo.read("2026-11-16");
    check("改名后只保留一条设备",
          folded.devices.size() == 1 && folded.devices.count("我的电脑") == 1 &&
              folded.devices.at("我的电脑").committed == 8);
    repo.renameDevice("我的电脑", "书房台式机", "win-11223344");
    const auto renamed1 = repo.read("2026-11-16");
    check("设备重命名迁移",
          renamed1.devices.size() == 1 && renamed1.devices.count("书房台式机") == 1 &&
              renamed1.devices.at("书房台式机").committed == 8 &&
              renamed1.devices.at("书房台式机").deviceId == "win-11223344");
    check("删除手机设备成功", repo.deleteDevice("Xiaomi 18 Fold", "android-aabbccdd"));
    const auto afterDel2 = repo.read("2026-11-17");
    check("删除设备后分设备表为空但保留天总量",
          afterDel2.devices.empty() && afterDel2.committed == 800);
    check("日期列表排序",
          repo.dates() ==
              std::vector<std::string>{"2026-11-16", "2026-11-17"});
    check("累计字数 808", repo.totalCommitted() == 808);

    const auto level = zg::TypingLevelProgress::of(repo.totalCommitted());
    check("808 字升到 Lv.2 初笔",
          level.number == 2 && level.title == "初笔" && level.intoLevel == 8 &&
              level.span == 2400);

    repo.clear();
    check("清空后累计为 0", repo.totalCommitted() == 0);
    std::filesystem::remove_all(tempPath, ec);
  }

  if (failures == 0) {
    std::puts("OK: 输入统计测试通过");
  }
  return failures == 0 ? 0 : 1;
}
