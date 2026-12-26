package com.sc.demand.init;

import com.sc.demand.entity.DemandApply;
import com.sc.demand.entity.DemandItem;
import com.sc.demand.entity.ReviewRecord;
import com.sc.demand.mapper.DemandApplyMapper;
import com.sc.demand.mapper.DemandItemMapper;
import com.sc.demand.mapper.ReviewRecordMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Component
public class DemandDataInitializer implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(DemandDataInitializer.class);
    @Autowired
    private DemandApplyMapper applyMapper;
    @Autowired
    private DemandItemMapper itemMapper;
    @Autowired
    private ReviewRecordMapper reviewMapper;

    @Override
    public void run(String... args) {
        if (applyMapper.selectCount(null) > 0) return;
        // ID=1 张伟申请、刘芳审批通过（400 件可下单）
        Long id1 = addApply(1L, "zhangwei", 2L, "12月产线备料（刘芳已审批）", LocalDate.now().plusDays(14), "APPROVED", 1);
        addItem(id1, 101L, 1L, "400", "0");
        addReview(id1, 3L, "APPROVED", "同意，注意按 MOQ 采购");

        // ID=2 张伟提交待评审（张伟自己点审批触发 40901，刘芳审批可过）
        Long id2 = addApply(2L, "liufang", 2L, "传动件安全库存补充（张伟待评审单）", LocalDate.now().plusDays(12), "PENDING", 1);
        addItem(id2, 102L, 2L, "300", "0");
        // 修正 id2 applicant 为张伟 2L（上面 applicant 参数写错则在此修正）
        DemandApply fix2 = applyMapper.selectById(id2);
        fix2.setApplicantId(2L);
        applyMapper.updateById(fix2);

        // ID=3 刘芳申请、张伟审批通过（部分物料已下部分）
        Long id3 = addApply(3L, "zhangwei", 3L, "电气与电子料季度备料（张伟已审批）", LocalDate.now().plusDays(18), "APPROVED", 1);
        addItem(id3, 103L, 3L, "40", "0");
        addItem(id3, 104L, 5L, "150", "50");
        addReview(id3, 2L, "APPROVED", "同意采购，优先补驱动器");

        // ID=4 张伟申请已下完转采购
        Long id4 = addApply(4L, "zhangwei", 2L, "标准件月度集中采购", LocalDate.now().plusDays(20), "ORDERED", 2);
        addItem(id4, 105L, 4L, "1000", "1000");
        addReview(id4, 3L, "APPROVED", "按常规协议价采购");

        log.info("已初始化 4 张演示需求申请单");
    }

    private Long addApply(Long fixedId, String tag, Long applicantId, String reason, LocalDate exp, String status, int version) {
        DemandApply a = new DemandApply();
        a.setApplyNo("DA202612" + String.format("%02d", fixedId));
        a.setApplicantId(applicantId);
        a.setReason(reason);
        a.setExpectedDate(exp);
        a.setStatus(status);
        a.setVersion(version);
        a.setCreatedAt(LocalDateTime.now().minusHours(3));
        a.setUpdatedAt(LocalDateTime.now());
        applyMapper.insert(a);
        return a.getId();
    }

    private void addItem(Long applyId, Long fixedItemId, Long materialId, String qty, String ordered) {
        DemandItem di = new DemandItem();
        di.setApplyId(applyId); di.setMaterialId(materialId);
        di.setQuantity(new BigDecimal(qty)); di.setOrderedQty(new BigDecimal(ordered));
        itemMapper.insert(di);
    }

    private void addReview(Long applyId, Long reviewerId, String decision, String opinion) {
        ReviewRecord r = new ReviewRecord();
        r.setApplyId(applyId); r.setReviewerId(reviewerId);
        r.setDecision(decision); r.setOpinion(opinion); r.setCreatedAt(LocalDateTime.now());
        reviewMapper.insert(r);
    }
}
