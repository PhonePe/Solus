/**
 * Copyright (c) 2026 Original Author(s), PhonePe India Pvt. Ltd.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.phonepe.solus;

import com.aerospike.client.BatchRecord;
import com.aerospike.client.BatchWrite;
import com.aerospike.client.IAerospikeClient;
import com.aerospike.client.Key;
import com.aerospike.client.Operation;
import com.aerospike.client.ResultCode;
import com.aerospike.client.policy.BatchPolicy;
import com.aerospike.client.policy.BatchWritePolicy;
import com.aerospike.client.policy.WritePolicy;
import com.phonepe.solus.config.DeDuperLevel;
import com.phonepe.solus.exception.ErrorCode;
import com.phonepe.solus.exception.SolusException;
import com.phonepe.solus.filter.impl.EntityWithBitPositions;
import com.phonepe.solus.store.aerospike.AerospikeDeDuperDataStore;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class AerospikeDeDuperDataStoreTest {
    private static final String CLIENT_ID = "offers";
    private static final String FARM = "NB6";
    private static final String NAMESPACE = "solus";
    private static final String SET_NAME = "coupons";
    private static final String DE_DUPER_NAME = "coupons";

    @Mock
    private IAerospikeClient aerospikeClient;

    private AerospikeDeDuperDataStore<String> dataStore;

    @Before
    public void setUp() {
        Mockito.lenient().when(aerospikeClient.getWritePolicyDefault()).thenReturn(new WritePolicy());
        Mockito.lenient().when(aerospikeClient.getBatchPolicyDefault()).thenReturn(new BatchPolicy());
        Mockito.lenient().when(aerospikeClient.getBatchWritePolicyDefault()).thenReturn(new BatchWritePolicy());
        dataStore = new AerospikeDeDuperDataStore<>(CLIENT_ID, FARM, aerospikeClient, NAMESPACE, SET_NAME);
    }

    @Test
    public void testUpdateUsesExpressionWriteInsteadOfPut() {
        EntityWithBitPositions<String> entity = EntityWithBitPositions.<String>builder()
                .entity("coupon-1")
                .bitPositions(Arrays.asList(1, 2, 3))
                .build();

        dataStore.update(DE_DUPER_NAME, 42L, DeDuperLevel.XDC, entity, 60_000L, 86400);

        Mockito.verify(aerospikeClient, Mockito.never())
                .put(Mockito.any(), Mockito.any(), Mockito.any());

        ArgumentCaptor<Operation> opsCaptor = ArgumentCaptor.forClass(Operation.class);
        Mockito.verify(aerospikeClient).operate(
                Mockito.any(WritePolicy.class),
                Mockito.any(Key.class),
                opsCaptor.capture());

        List<Operation> ops = opsCaptor.getAllValues();
        Assert.assertEquals(3, ops.size());
        for (Operation op : ops) {
            Assert.assertEquals(Operation.Type.EXP_MODIFY, op.type);
            Assert.assertNotEquals(Operation.Type.ADD, op.type);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBatchUpdateUsesExpressionWriteInsteadOfAdd() {
        EntityWithBitPositions<String> entity = EntityWithBitPositions.<String>builder()
                .entity("coupon-1")
                .bitPositions(Arrays.asList(5, 10))
                .build();
        Map<Long, List<EntityWithBitPositions<String>>> grouped =
                Collections.singletonMap(7L, Collections.singletonList(entity));

        Mockito.when(aerospikeClient.operate(Mockito.any(BatchPolicy.class), Mockito.anyList()))
                .thenAnswer(invocation -> {
                    List<BatchRecord> records = invocation.getArgument(1);
                    for (BatchRecord record : records) {
                        record.resultCode = ResultCode.OK;
                    }
                    return true;
                });

        dataStore.batchUpdate(DE_DUPER_NAME, DeDuperLevel.XDC, grouped, 60_000L, 86400);

        ArgumentCaptor<List<BatchRecord>> recordsCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(aerospikeClient).operate(Mockito.any(BatchPolicy.class), recordsCaptor.capture());

        List<BatchRecord> records = recordsCaptor.getValue();
        Assert.assertEquals(1, records.size());
        Assert.assertTrue(records.get(0) instanceof BatchWrite);
        BatchWrite batchWrite = (BatchWrite) records.get(0);
        Assert.assertEquals(2, batchWrite.ops.length);
        for (Operation op : batchWrite.ops) {
            Assert.assertEquals(Operation.Type.EXP_MODIFY, op.type);
            Assert.assertNotEquals(Operation.Type.ADD, op.type);
        }
    }

    @Test
    public void testBatchUpdateThrowsSolusExceptionOnFailingBatchRecord() {
        EntityWithBitPositions<String> entity = EntityWithBitPositions.<String>builder()
                .entity("coupon-1")
                .bitPositions(Arrays.asList(5, 10))
                .build();
        Map<Long, List<EntityWithBitPositions<String>>> grouped =
                Collections.singletonMap(7L, Collections.singletonList(entity));

        Mockito.when(aerospikeClient.operate(Mockito.any(BatchPolicy.class), Mockito.anyList()))
                .thenAnswer(invocation -> {
                    List<BatchRecord> records = invocation.getArgument(1);
                    for (BatchRecord record : records) {
                        record.resultCode = ResultCode.TIMEOUT;
                    }
                    return false;
                });

        try {
            dataStore.batchUpdate(DE_DUPER_NAME, DeDuperLevel.XDC, grouped, 60_000L, 86400);
            Assert.fail("Expected SolusException when a BatchRecord fails");
        } catch (SolusException e) {
            Assert.assertEquals(ErrorCode.AEROSPIKE_ERROR, e.getErrorCode());
        }
    }
}
