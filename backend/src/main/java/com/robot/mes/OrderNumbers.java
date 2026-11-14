package com.robot.mes;

import java.math.BigInteger;

final class OrderNumbers {
    static final String PRODUCTION_PREFIX="WO-";
    static final String REPAIR_PREFIX="RW-";

    private OrderNumbers() {}

    static BigInteger sequence(String orderNo,String prefix) {
        if(!orderNo.startsWith(prefix)) return null;
        String suffix=orderNo.substring(prefix.length());
        return suffix.matches("[0-9]+")?new BigInteger(suffix):null;
    }

    static String format(String prefix,BigInteger sequence) {
        String digits=sequence.toString();
        if(prefix.length()+digits.length()>60) throw ApiError.conflict("工单编号已达到最大值");
        return prefix+"0".repeat(Math.max(0,5-digits.length()))+digits;
    }
}
