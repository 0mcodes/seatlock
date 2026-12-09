package com.omcodes.seatlock.common.persistence;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.repository.query.Param;

import java.sql.SQLException;

public final class ConstraintViolations {

    private static final String UNIQUE_VIOLATION = "23505";

    private ConstraintViolations(){

    }

    public static boolean isUniqueViolation(DataIntegrityViolationException e){
        Throwable root = NestedExceptionUtils.getMostSpecificCause(e);
        return root instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState());
    }
}
