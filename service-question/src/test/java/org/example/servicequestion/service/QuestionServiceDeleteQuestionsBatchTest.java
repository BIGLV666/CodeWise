package org.example.servicequestion.service;

import org.example.servicequestion.mapper.QuestionMapper;
import org.example.servicequestion.mapper.SubmitRecordMapper;
import org.example.servicequestion.mapper.TestCaseMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 批量清理题目：分片大小、空入参与幂等返回。 */
@ExtendWith(MockitoExtension.class)
class QuestionServiceDeleteQuestionsBatchTest {

    @Mock
    private QuestionMapper questionMapper;

    @Mock
    private TestCaseMapper testCaseMapper;

    @Mock
    private SubmitRecordMapper submitRecordMapper;

    @InjectMocks
    private QuestionService questionService;

    @Test
    void emptyAndNullInputsDoNothing() {
        assertThat(questionService.deleteQuestionsBatch(null)).isZero();
        assertThat(questionService.deleteQuestionsBatch(List.of())).isZero();
        verifyNoInteractions(questionMapper, testCaseMapper, submitRecordMapper);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void largeListIsDeletedInChunksOfFiveHundred() {
        List<Long> ids = IntStream.rangeClosed(1, 1200).mapToObj(Long::valueOf).toList();
        when(questionMapper.deleteBatchIds(anyCollection())).thenAnswer(
                invocation -> ((Collection<?>) invocation.getArgument(0)).size());

        int deleted = questionService.deleteQuestionsBatch(ids);

        assertThat(deleted).isEqualTo(1200);
        ArgumentCaptor<Collection<? extends Serializable>> questionChunks =
                (ArgumentCaptor) ArgumentCaptor.forClass(Collection.class);
        verify(questionMapper, times(3)).deleteBatchIds(questionChunks.capture());
        assertThat(questionChunks.getAllValues()).extracting(Collection::size)
                .containsExactly(500, 500, 200);

        List<List<Long>> caseChunks = new ArrayList<>();
        ArgumentCaptor<List<Long>> caseCaptor = ArgumentCaptor.forClass(List.class);
        verify(testCaseMapper, times(3)).deleteByQuestionIds(caseCaptor.capture());
        caseChunks.addAll(caseCaptor.getAllValues());
        assertThat(caseChunks).extracting(List::size).containsExactly(500, 500, 200);
        assertThat(caseChunks.getFirst().getFirst()).isEqualTo(1L);
        assertThat(caseChunks.getLast().getLast()).isEqualTo(1200L);
        verifyNoInteractions(submitRecordMapper);
    }

    @Test
    void missingRowsAreTreatedAsAlreadyDeleted() {
        when(questionMapper.deleteBatchIds(anyCollection())).thenReturn(0);

        assertThat(questionService.deleteQuestionsBatch(List.of(1L, 2L))).isZero();

        verify(questionMapper).deleteBatchIds(anyCollection());
        verify(testCaseMapper).deleteByQuestionIds(List.of(1L, 2L));
        verifyNoInteractions(submitRecordMapper);
    }
}
