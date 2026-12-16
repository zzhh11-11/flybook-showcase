package com.flight.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UpdateUserRequest {

    @Size(max = 50, message = "真实姓名长度不能超过50位")
    // NOTE: no length bound inside the pattern. It used to be {0,50}, duplicating the
    // @Size above -- so a 51-character name violated BOTH constraints and Hibernate
    // Validator reported whichever it happened to evaluate first, making the API message
    // (and UserControllerTest.updateProfile_realNameTooLong) flip between runs. Length is
    // @Size's job; this pattern only decides which characters are allowed.
    @Pattern(regexp = "^[\\u4e00-\\u9fa5a-zA-Z0-9_\\- ]*$", message = "真实姓名只能包含中文、字母、数字、空格、下划线和短横线")
    private String realName;

    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    @Email(message = "邮箱格式不正确")
    private String email;

    @Pattern(
            regexp = "^[1-9]\\d{5}(19|20)\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx]$",
            message = "身份证号格式不正确")
    private String idCard;
}
