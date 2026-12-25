// 输入统计单测：按键累加、改错识别、速度与字数计算、等级门槛、磁盘读写与多日合并。
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>

#include "core/paths.h"
#include "core/quick_phrases.h"
#include "core/settings.h"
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
    const zg::DeviceKey pcKey{"B650M AORUS ELITE AX ICE", "win-11223344"};
    check("读回第一天字数", loaded1.committed == 6);
    check("读回第一天速度", loaded1.charsPerMinute() == 60);
    check("读回第一天改错", loaded1.topTypos().size() == 1);
    check("读回第一天按设备统计",
          loaded1.devices.count(pcKey) == 1 &&
              loaded1.devices.at(pcKey).committed == 6 &&
              loaded1.devices.at(pcKey).deviceId == "win-11223344" &&
              loaded1.devices.at(pcKey).charsPerMinute() == 60);
    // 同一天若以新名字 + 同 deviceId 再次 merge，应自动折叠为新名字而不产生两条设备
    zg::TypingStats extra;
    extra.date = "2026-11-16";
    extra.committed = 2;
    extra.keystrokes = 4;
    extra.typingMs = 2000;
    check("同 deviceId 改名合并", repo.merge(extra, "我的电脑", "win-11223344"));
    const auto folded = repo.read("2026-11-16");
    const zg::DeviceKey myPcKey{"我的电脑", "win-11223344"};
    check("改名后只保留一条设备",
          folded.devices.size() == 1 && folded.devices.count(myPcKey) == 1 &&
              folded.devices.at(myPcKey).committed == 8);
    repo.renameDevice("我的电脑", "书房台式机", "win-11223344");
    const auto renamed1 = repo.read("2026-11-16");
    const zg::DeviceKey studyPcKey{"书房台式机", "win-11223344"};
    check("设备重命名迁移",
          renamed1.devices.size() == 1 && renamed1.devices.count(studyPcKey) == 1 &&
              renamed1.devices.at(studyPcKey).committed == 8 &&
              renamed1.devices.at(studyPcKey).deviceId == "win-11223344");
    check("删除手机设备成功", repo.deleteDevice("Xiaomi 18 Fold", "android-aabbccdd"));
    const auto afterDel2 = repo.read("2026-11-17");
    check("删除设备后分设备表为空但保留天总量",
          afterDel2.devices.empty() && afterDel2.committed == 800);

    // 同名不同 deviceId 共存时，删除或重命名只影响目标 deviceId
    zg::TypingStats dupA;
    dupA.date = "2026-11-18";
    dupA.committed = 50;
    dupA.keystrokes = 100;
    dupA.typingMs = 15000;
    zg::TypingStats dupB = dupA;
    dupB.committed = 30;
    check("同名设备 A 写入", repo.merge(dupA, "B650M AORUS", "win-11111111"));
    check("同名设备 B 写入", repo.merge(dupB, "B650M AORUS", "win-22222222"));
    const auto bothDup = repo.read("2026-11-18");
    check("同一天同名不同 ID 共存", bothDup.devices.size() == 2);
    check("仅删除同名设备 B", repo.deleteDevice("B650M AORUS", "win-22222222"));
    const auto afterDelB = repo.read("2026-11-18");
    check("删除 B 后 A 完整保留",
          afterDelB.devices.size() == 1 &&
              afterDelB.devices.count(zg::DeviceKey{"B650M AORUS", "win-11111111"}) == 1);
    check("再写入同名设备 C", repo.merge(dupB, "B650M AORUS", "win-33333333"));
    repo.renameDevice("B650M AORUS", "工作台式机", "win-11111111");
    const auto afterRenA = repo.read("2026-11-18");
    check("重命名 A 不影响同名 C",
          afterRenA.devices.size() == 2 &&
              afterRenA.devices.count(zg::DeviceKey{"工作台式机", "win-11111111"}) == 1 &&
              afterRenA.devices.count(zg::DeviceKey{"B650M AORUS", "win-33333333"}) == 1);

    check("日期列表排序",
          repo.dates() ==
              std::vector<std::string>{"2026-11-16", "2026-11-17", "2026-11-18"});
    check("累计字数 918", repo.totalCommitted() == 918);

    const auto level = zg::TypingLevelProgress::of(repo.totalCommitted());
    check("918 字升到 Lv.2 初笔",
          level.number == 2 && level.title == "初笔" && level.intoLevel == 118 &&
              level.span == 2400);

    repo.clear();
    check("清空后累计为 0", repo.totalCommitted() == 0);
    std::filesystem::remove_all(tempPath, ec);
  }

  // 验证 persistentDeviceId 落在 <home>/data/device_id.txt（而非只读系统 dataDir）且多次调用稳定一致
  {
    const std::filesystem::path homePath =
        std::filesystem::temp_directory_path() / "zg-device-id-test";
    std::error_code homeEc;
    std::filesystem::remove_all(homePath, homeEc);
    std::filesystem::create_directories(homePath, homeEc);
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", zg::pathToUtf8(homePath).c_str());
#else
    setenv("ZHEGUANG_HOME", zg::pathToUtf8(homePath).c_str(), 1);
#endif
    const std::string id1 = zg::persistentDeviceId();
    const std::string id2 = zg::persistentDeviceId();
    const std::string expectedFile = zg::pathToUtf8(homePath / "data" / "device_id.txt");
    check("persistentDeviceId 非空且两次调用一致", !id1.empty() && id1 == id2);
    check("device_id.txt 写入用户可写目录",
          std::filesystem::is_regular_file(zg::utf8Path(expectedFile), homeEc) &&
              zg::readFile(expectedFile).find(id1) != std::string::npos);
    std::filesystem::remove_all(homePath, ec);
  }

  // 语音输入统计：不受 24 字粘贴上限限制，按说话耗时计入速度，支持多段不重复计时与取消不入账
  {
    std::string voiceDay = "2026-11-19";
    zg::TypingStatsSession voiceSession([&voiceDay]() { return voiceDay; });

    // 1) 长语音句（27 字 > kMaxCommitLength=24）耗时 6000ms -> 270 字/分
    voiceSession.voiceStart(1000);
    voiceSession.voiceCommit(
        "今天下午三点在会议室讨论一下接下来的产品需求规划和排期", 7000, true);
    voiceSession.voiceCancel();

    auto batches1 = voiceSession.drain();
    check("语音长句 drain 出一批", batches1.size() == 1);
    const auto &v1 = batches1.front();
    check("语音长句 27 字全部计入", v1.committed == 27);
    check("语音长句上屏次数 1", v1.commits == 1);
    check("语音长句不计按键次数", v1.keystrokes == 0);
    check("语音长句不计入词频", v1.wordCounts.empty());
    check("语音长句耗时 6000ms", v1.typingMs == 6000);
    check("语音长句速度 270 字/分", v1.charsPerMinute() == 270);

    // 2) 多段 SegmentFinal + Final（含松手后离线精校延迟 500ms）不重复计字也不重复计时
    voiceSession.voiceStart(10000);
    voiceSession.voiceCommit("测试语音，", 13000, true);  // 5 字, 3000ms
    voiceSession.voiceCommit("效果很好。", 15500, true, 15000);  // 5 字, 15000-13000=2000ms
    voiceSession.voiceCancel();
    auto batches2 = voiceSession.drain();
    check("多段语音 drain 出一批", batches2.size() == 1);
    const auto &v2 = batches2.front();
    check("多段语音总字数 10", v2.committed == 10);
    check("多段语音上屏次数 2", v2.commits == 2);
    check("多段语音总耗时 5000ms", v2.typingMs == 5000);
    check("多段语音速度 120 字/分", v2.charsPerMinute() == 120);

    // 3) 长时间静音后只说 2 字，单段耗时按 2 * kMaxVoiceMsPerChar (4000ms) 封顶
    voiceSession.voiceStart(20000);
    voiceSession.voiceCommit("你好", 80000, true);
    voiceSession.voiceCancel();
    auto batches3 = voiceSession.drain();
    check("长静音语音封顶耗时 4000ms",
          batches3.size() == 1 && batches3.front().committed == 2 &&
              batches3.front().typingMs == 4000);

    // 4) 取消或关闭今日输入统计时不入账
    voiceSession.voiceStart(90000);
    voiceSession.voiceCancel();
    voiceSession.voiceStart(91000);
    voiceSession.voiceCommit("关闭统计不记", 93000, /*trackToday=*/false);
    voiceSession.voiceCancel();
    check("取消和关闭统计无待落盘记录", !voiceSession.hasPending());

    // 5) 键盘与语音混合输入不重叠计时
    voiceSession.key("n", 100000, zg::StatsKeyKind::Letter);
    voiceSession.key("i", 100500, zg::StatsKeyKind::Letter);
    voiceSession.key("空格", 101000, zg::StatsKeyKind::Other);
    voiceSession.commit("你", 101000, true, true);  // 1000ms, 1 字
    voiceSession.voiceStart(102000);
    voiceSession.voiceCommit("语音输入测试内容", 106000, true);  // 4000ms, 8 字
    voiceSession.voiceCancel();
    voiceSession.key("h", 106500, zg::StatsKeyKind::Letter);  // +500ms
    voiceSession.key("a", 107000, zg::StatsKeyKind::Letter);  // +500ms
    voiceSession.commit("哈", 107000, true, true);  // 1 字
    auto batches5 = voiceSession.drain();
    check("键语混输字数 10", batches5.size() == 1 && batches5.front().committed == 10);
    check("键语混输总时长 6000ms",
          batches5.size() == 1 && batches5.front().typingMs == 6000);
    check("键语混输速度 100 字/分",
          batches5.size() == 1 && batches5.front().charsPerMinute() == 100);
  }

  // 快捷短语识别与部分选字剔除：精确匹配 quick_phrase_<schema>.txt，不误伤正常拼音输入
  {
    const std::filesystem::path qpHome =
        std::filesystem::temp_directory_path() / "zg-qp-lookup-test";
    std::error_code qpEc;
    std::filesystem::remove_all(qpHome, qpEc);
    std::filesystem::create_directories(qpHome / "user", qpEc);
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", zg::pathToUtf8(qpHome).c_str());
#else
    setenv("ZHEGUANG_HOME", zg::pathToUtf8(qpHome).c_str(), 1);
#endif
    zg::QuickPhraseLookup::instance().reset();
    zg::writeFile(zg::pathToUtf8(qpHome / "user" / "quick_phrase_pinyin.txt"),
                  "# Rime table\n#@db_name\tquick_phrase_pinyin\n"
                  "#@db_type\ttabledb\n"
                  "test@example.com\tyx\t100\n"
                  "北京市海淀区\tdz\t100\n");

    auto &lookup = zg::QuickPhraseLookup::instance();
    check("快捷短语精准命中英文邮箱",
          lookup.matches("zheguang_pinyin", "yx", "test@example.com"));
    check("快捷短语忽略分隔符命中中文短语",
          lookup.matches("zheguang_pinyin", "d'z", "北京市海淀区"));
    check("快捷短语支持部分选字前缀命中",
          lookup.matches("zheguang_pinyin", "dznihao", "北京市海淀区"));
    check("完整手打同文本不被误判为快捷短语",
          !lookup.matches("zheguang_pinyin", "beijingshihaidianqu", "北京市海淀区"));
    check("普通词不被误判为快捷短语",
          !lookup.matches("zheguang_pinyin", "nihao", "你好"));
    check("部分选字剔除快捷短语片段仅保留手打部分",
          zg::stripQuickPhraseParts("test@example.com你好", {"test@example.com"}) ==
              "你好");

    lookup.reset();
    std::filesystem::remove_all(qpHome, qpEc);
  }

  if (failures == 0) {
    std::puts("OK: 输入统计测试通过");
  }
  return failures == 0 ? 0 : 1;
}
