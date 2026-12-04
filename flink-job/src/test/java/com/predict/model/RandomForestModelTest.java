package com.predict.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 契约测试：JSON 模型加载 + 推理（先按 scaler 标准化，再按树阈值比较）。 */
class RandomForestModelTest {

    /** 单棵树：标准化后的 feature0 <= 0 走左(类别0)，否则走右(类别1)。 */
    private static final String SINGLE_TREE = "{"
            + "\"scaler\":{\"mean\":[50,1,0.1,0],\"scale\":[10,1,0.1,5]},"
            + "\"trees\":[{"
            + "\"feature\":[0,-2,-2],\"threshold\":[0.0,-2,-2],"
            + "\"children_left\":[1,-1,-1],\"children_right\":[2,-1,-1],"
            + "\"value\":[[0,0],[10,0],[0,10]]}]"
            + "}";

    @Test
    void normalizesBeforeSplitting() throws Exception {
        RandomForestModel model = RandomForestModel.fromJson(SINGLE_TREE);
        // (60-50)/10 = 1.0 > 0 -> 右子树 -> 异常
        assertEquals(1.0, model.predict(new double[]{60, 1, 0.1, 0}), 1e-9);
        // (40-50)/10 = -1.0 <= 0 -> 左子树 -> 正常
        assertEquals(0.0, model.predict(new double[]{40, 1, 0.1, 0}), 1e-9);
        // 恰好等于阈值：Spark/sklearn 语义是 <= 走左
        assertEquals(0.0, model.predict(new double[]{50, 1, 0.1, 0}), 1e-9);
    }

    @Test
    void scoreIsVoteRatioAcrossTrees() throws Exception {
        // 第二棵树左右子树互换：同样的输入投"正常"，两棵树各一票 -> 0.5
        String twoTrees = "{"
                + "\"scaler\":{\"mean\":[50,1,0.1,0],\"scale\":[10,1,0.1,5]},"
                + "\"trees\":["
                + "{\"feature\":[0,-2,-2],\"threshold\":[0.0,-2,-2],\"children_left\":[1,-1,-1],\"children_right\":[2,-1,-1],\"value\":[[0,0],[10,0],[0,10]]},"
                + "{\"feature\":[0,-2,-2],\"threshold\":[0.0,-2,-2],\"children_left\":[2,-1,-1],\"children_right\":[1,-1,-1],\"value\":[[0,0],[10,0],[0,10]]}"
                + "]}";
        RandomForestModel model = RandomForestModel.fromJson(twoTrees);
        assertEquals(0.5, model.predict(new double[]{60, 1, 0.1, 0}), 1e-9);
    }

    @Test
    void rejectsModelWithoutScaler() {
        assertThrows(IllegalArgumentException.class,
                () -> RandomForestModel.fromJson("{\"trees\":[]}"));
    }
}
