package com.example.servicequiznest.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.example.servicequiznest.entity.Group;
import com.example.servicequiznest.enums.GroupType;
import com.example.servicequiznest.mapper.GroupMapper;
import com.example.servicequiznest.mapper.GroupMemberMapper;
import com.example.servicequiznest.vo.GroupVO;
import org.example.serviceapi.dto.CursorPageResult;
import org.example.serviceapi.dto.Result;
import org.example.serviceapi.dto.user.UserDto;
import org.example.serviceapi.exception.BizException;
import org.example.serviceapi.exception.CommonErrorCode;
import org.example.serviceapi.feign.UserFeignClient;
import org.example.servicecommon.until.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.outboxpro.core.OutboxProPublisher;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link GroupService#CursorGroups} 的游标分页契约测试。
 *
 * <p>覆盖：登录校验、pageSize 默认值/上限、lastGroupId 游标条件、
 * nextCursor 只取本页已返回的最后一条（不能是多查的第 pageSize+1 条）、
 * 创建人信息批量查询与降级。</p>
 */
@ExtendWith(MockitoExtension.class)
class GroupServiceCursorTest {

    private static final long USER_ID = 9L;

    @Mock
    private GroupMapper groupMapper;

    @Mock
    private GroupMemberMapper groupMemberMapper;

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private OutboxProPublisher outboxPublisher;

    @Mock
    private UserFeignClient userFeignClient;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private GroupQuestionService groupQuestionService;

    private GroupService groupService;

    @BeforeEach
    void setUp() {
        UserContext.setUserId(USER_ID);
        groupService = new GroupService(
                groupMapper, groupMemberMapper, redisTemplate, outboxPublisher,
                userFeignClient, transactionTemplate, groupQuestionService);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("未登录/非法 userId：直接拒绝，不查小组也不查用户服务")
    void invalidUserRejected() {
        UserContext.clear();
        assertCode(CommonErrorCode.TOKEN_INVALID);
        UserContext.setUserId(0L);
        assertCode(CommonErrorCode.TOKEN_INVALID);
        verifyNoInteractions(groupMapper);
    }

    @Test
    @DisplayName("pageSize：空/非正数取默认 20，超过 50 截断到 50")
    void pageSizeIsNormalized() {
        when(groupMapper.selectList(any())).thenReturn(List.of());

        groupService.CursorGroups(null, null);
        groupService.CursorGroups(null, 0);
        groupService.CursorGroups(null, -5);
        groupService.CursorGroups(null, 100);
        groupService.CursorGroups(null, 50);

        ArgumentCaptor<Wrapper<Group>> captor = wrapperCaptor();
        verify(groupMapper, times(5)).selectList(captor.capture());
        List<String> sqls = captor.getAllValues().stream()
                .map(wrapper -> ((QueryWrapper<Group>) wrapper).getSqlSegment())
                .toList();
        assertThat(sqls).extracting(sql -> sql.substring(sql.indexOf("LIMIT")))
                .containsExactly("LIMIT 21", "LIMIT 21", "LIMIT 21", "LIMIT 51", "LIMIT 51");
        verifyNoInteractions(userFeignClient);
    }

    @Test
    @DisplayName("游标条件：按 group_id 升序；lastGroupId 为空/非正数首页，正数追加 group_id >")
    void lastGroupIdBuildsCursorCondition() {
        when(groupMapper.selectList(any())).thenReturn(List.of());

        groupService.CursorGroups(null, 10);
        groupService.CursorGroups(0L, 10);
        groupService.CursorGroups(123L, 10);

        ArgumentCaptor<Wrapper<Group>> captor = wrapperCaptor();
        verify(groupMapper, times(3)).selectList(captor.capture());
        assertThat(captor.getAllValues().get(0).getSqlSegment())
                .contains("ORDER BY group_id ASC")
                .doesNotContain("group_id >");
        assertThat(captor.getAllValues().get(1).getSqlSegment())
                .doesNotContain("group_id >");
        assertThat(captor.getAllValues().get(2).getSqlSegment())
                .contains("group_id >");
    }

    @Test
    @DisplayName("分页：多查一条判断 hasNext，nextCursor 取本页最后一条已返回的小组 ID")
    void returnsPageWithCursorOfLastConsumedRecord() {
        when(groupMapper.selectList(any())).thenReturn(List.of(
                group(1L, 101L, "g1"),
                group(2L, 101L, "g2"),
                group(3L, 102L, "g3")));
        Map<Long, UserDto> users = new LinkedHashMap<>();
        users.put(101L, user("小明", "avatar-101"));
        when(userFeignClient.getUserList(any())).thenReturn(Result.success(users));

        CursorPageResult<GroupVO> page = groupService.CursorGroups(null, 2);

        assertThat(page.getHasNext()).isTrue();
        assertThat(page.getNextCursor()).as("nextCursor 不能是多查出来的第 3 条").isEqualTo(2L);
        assertThat(page.getTotal()).isEqualTo(2L);
        assertThat(page.getRecords()).extracting(GroupVO::groupId).containsExactly(1L, 2L);
        assertThat(page.getRecords().getFirst())
                .extracting(GroupVO::ownerId, GroupVO::ownerNickName, GroupVO::ownerAvatarUrl,
                        GroupVO::groupType, GroupVO::memberCount)
                .containsExactly(101L, "小明", "avatar-101", GroupType.INVITE, 3L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> idsCaptor = ArgumentCaptor.forClass(List.class);
        verify(userFeignClient).getUserList(idsCaptor.capture());
        assertThat(idsCaptor.getValue()).as("只批量查询本页创建人且去重").containsExactly(101L);
    }

    @Test
    @DisplayName("末页：没有更多数据时 hasNext=false、nextCursor=null")
    void lastPageHasNoNextCursor() {
        when(groupMapper.selectList(any())).thenReturn(List.of(
                group(11L, 101L, "g11"),
                group(12L, 102L, "g12")));
        when(userFeignClient.getUserList(any())).thenReturn(Result.success(Map.of()));

        CursorPageResult<GroupVO> page = groupService.CursorGroups(10L, 2);

        assertThat(page.getHasNext()).isFalse();
        assertThat(page.getNextCursor()).isNull();
        assertThat(page.getRecords()).extracting(GroupVO::groupId).containsExactly(11L, 12L);
        assertThat(page.getRecords()).allSatisfy(vo -> {
            assertThat(vo.ownerNickName()).isNull();
            assertThat(vo.ownerAvatarUrl()).isNull();
        });
    }

    @Test
    @DisplayName("空结果：不调用用户服务，返回空页")
    void emptyResultSkipsUserService() {
        when(groupMapper.selectList(any())).thenReturn(List.of());

        CursorPageResult<GroupVO> page = groupService.CursorGroups(null, 20);

        assertThat(page.getRecords()).isEmpty();
        assertThat(page.getNextCursor()).isNull();
        assertThat(page.getHasNext()).isFalse();
        assertThat(page.getTotal()).isZero();
        verifyNoInteractions(userFeignClient);
    }

    @Test
    @DisplayName("用户服务异常/返回失败：统一转 DOWNSTREAM_UNAVAILABLE")
    void userServiceFailureMapsToDownstreamUnavailable() {
        when(groupMapper.selectList(any())).thenReturn(List.of(group(1L, 101L, "g1")));

        when(userFeignClient.getUserList(any()))
                .thenThrow(new RuntimeException("connection refused"))
                .thenReturn(Result.error(CommonErrorCode.INTERNAL_ERROR));
        assertCode(CommonErrorCode.DOWNSTREAM_UNAVAILABLE);
        assertCode(CommonErrorCode.DOWNSTREAM_UNAVAILABLE);
    }

    @Test
    @DisplayName("并发读取：不同请求的 lastGroupId 互不串扰")
    void concurrentReadsAreIsolated() throws Exception {
        when(groupMapper.selectList(any())).thenReturn(List.of(group(1000L, 101L, "g")));
        when(userFeignClient.getUserList(any())).thenReturn(Result.success(Map.of()));

        int total = 40;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<CursorPageResult<GroupVO>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < total; i++) {
                long lastId = 100L + i;
                futures.add(pool.submit(() -> {
                    UserContext.setUserId(USER_ID);
                    try {
                        return groupService.CursorGroups(lastId, 10);
                    } finally {
                        UserContext.clear();
                    }
                }));
            }
            for (Future<CursorPageResult<GroupVO>> future : futures) {
                CursorPageResult<GroupVO> page = future.get(10, TimeUnit.SECONDS);
                assertThat(page.getRecords()).hasSize(1);
                assertThat(page.getRecords().getFirst().groupId()).isEqualTo(1000L);
            }
        } finally {
            pool.shutdownNow();
        }
        verify(groupMapper, times(total)).selectList(any());
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Wrapper<Group>> wrapperCaptor() {
        return ArgumentCaptor.forClass(Wrapper.class);
    }

    private void assertCode(org.example.serviceapi.exception.ErrorCode expected) {
        assertThatThrownBy(() -> groupService.CursorGroups(null, 20))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(expected.getCode());
    }

    private static Group group(long groupId, long ownerId, String name) {
        Group group = new Group();
        group.setGroupId(groupId);
        group.setUserId(ownerId);
        group.setGroupName(name);
        group.setGroupDescription("desc-" + name);
        group.setGroupType(GroupType.INVITE);
        group.setMemberCount(3L);
        return group;
    }

    private static UserDto user(String nickName, String avatarUrl) {
        UserDto user = new UserDto();
        user.setNickName(nickName);
        user.setAvatarUrl(avatarUrl);
        return user;
    }
}
