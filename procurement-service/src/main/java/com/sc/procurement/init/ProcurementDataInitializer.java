package com.sc.procurement.init;

import com.sc.procurement.entity.*;
import com.sc.procurement.mapper.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Component
public class ProcurementDataInitializer implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(ProcurementDataInitializer.class);
    @Autowired
    private PurchaseOrderMapper poMapper;
    @Autowired
    private PoItemMapper poItemMapper;
    @Autowired
    private PoNegotiationMapper negMapper;
    @Autowired
    private DeliveryNoteMapper deliveryMapper;
    @Autowired
    private DeliveryItemMapper deliveryItemMapper;

    @Override
    public void run(String... args) {
        if (poMapper.selectCount(null) > 0) return;
        LocalDateTime now = LocalDateTime.now();

        // PO-1：供应商A，已确认（可直接发 ASN 发货）
        PurchaseOrder p1 = addPo("PO202612010001", 1L, 4L, "35400.00", LocalDate.now().plusDays(10), "CONFIRMED", now);
        Long pi1 = addPoItem(p1, null, 1L, "300", "118.00", "35400.00", "0");

        // PO-2：供应商A，待确认（供应商A可直接确认，或演示下单后确认）
        PurchaseOrder p2 = addPo("PO202612020002", 1L, 4L, "6400.00", LocalDate.now().plusDays(7), "PENDING_CONFIRM", now);
        addPoItem(p2, null, 2L, "100", "64.00", "6400.00", "0");

        // PO-3：供应商A，交期异议中（采购员可直接处理异议）
        PurchaseOrder p3 = addPo("PO202612030003", 1L, 4L, "12800.00", LocalDate.now().plusDays(12), "DISPUTED", now);
        addPoItem(p3, null, 2L, "200", "64.00", "12800.00", "0");
        PoNegotiation neg = new PoNegotiation();
        neg.setPoId(p3.getId()); neg.setOldDate(LocalDate.now().plusDays(12)); neg.setProposedDate(LocalDate.now().plusDays(15));
        neg.setReason("原材料排产紧张，申请顺延 3 天交货"); neg.setStatus("PENDING"); neg.setCreatedAt(now);
        negMapper.insert(neg);

        // PO-4：供应商B 的订单（用于验证供应商A绝对不能看到！）
        PurchaseOrder p4 = addPo("PO202612040004", 2L, 4L, "290000.00", LocalDate.now().plusDays(14), "CONFIRMED", now);
        addPoItem(p4, null, 3L, "200", "1450.00", "290000.00", "0");

        // 一张供应商A的在途送货单 ASN（可直接演示到货签收与防超收/幂等）
        DeliveryNote dn = new DeliveryNote();
        dn.setAsnNo("ASN202612010001"); dn.setPoId(p1.getId()); dn.setSupplierId(1L);
        dn.setLogisticsNo("SF1234567890"); dn.setShipDate(LocalDate.now()); dn.setStatus("SHIPPED"); dn.setCreatedAt(now);
        deliveryMapper.insert(dn);
        DeliveryItem di = new DeliveryItem();
        di.setDeliveryId(dn.getId()); di.setPoItemId(pi1); di.setMaterialId(1L);
        di.setShipQty(new BigDecimal("80")); di.setReceivedQty(BigDecimal.ZERO);
        deliveryItemMapper.insert(di);

        log.info("已初始化 4 张演示采购订单（含供应商A/B隔离对照）与 1 张在途送货单");
    }

    private PurchaseOrder addPo(String poNo, Long supplierId, Long buyerId, String total, LocalDate exp, String status, LocalDateTime now) {
        PurchaseOrder p = new PurchaseOrder();
        p.setPoNo(poNo); p.setSupplierId(supplierId); p.setBuyerId(buyerId);
        p.setTotalAmount(new BigDecimal(total)); p.setExpectedDate(exp); p.setStatus(status);
        p.setConfirmDeadline(now.plusHours(48)); p.setVersion(0); p.setCreatedAt(now.minusDays(1)); p.setUpdatedAt(now);
        poMapper.insert(p);
        return p;
    }

    private Long addPoItem(PurchaseOrder po, Long diId, Long mid, String qty, String price, String amount, String recv) {
        PoItem pi = new PoItem();
        pi.setPoId(po.getId()); pi.setDemandItemId(diId); pi.setMaterialId(mid);
        pi.setQuantity(new BigDecimal(qty)); pi.setUnitPrice(new BigDecimal(price));
        pi.setAmount(new BigDecimal(amount)); pi.setReceivedQty(new BigDecimal(recv));
        poItemMapper.insert(pi);
        return pi.getId();
    }
}
