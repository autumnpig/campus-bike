package cn.campusbike.http;

import java.util.function.Supplier;

public interface IdempotencyStore {
  /**
   * 认领去重键并返回原受理记录。
   *
   * <p>受理操作与记录必须在同一事务提交，失败时由事务释放认领并撤销受理。
   *
   * @param accept 仅由成功认领去重键的调用执行，返回响应引用
   */
  IdempotencyRecord getOrCreate(String dedupKey, String payloadHash, Supplier<String> accept);
}
