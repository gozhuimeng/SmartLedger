package com.javawork.SmartLedger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.config.JwtService;
import com.javawork.SmartLedger.dto.LoginRequest;
import com.javawork.SmartLedger.dto.RegisterRequest;
import com.javawork.SmartLedger.entity.SysUser;
import com.javawork.SmartLedger.mapper.SysUserMapper;
import com.javawork.SmartLedger.vo.AuthResponse;
import com.javawork.SmartLedger.vo.UserInfo;

@Service
@RequiredArgsConstructor
public class AuthService {

	private final SysUserMapper userMapper;

	private final PasswordEncoder passwordEncoder;

	private final JwtService jwtService;

	private final CategoryService categoryService;

	@Transactional
	public AuthResponse register(RegisterRequest request) {
		String username = request.username().trim();
		boolean exists = this.userMapper
			.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)) > 0;
		if (exists) {
			throw new BizException(ErrorCode.CONFLICT, "用户名已存在");
		}

		SysUser user = new SysUser();
		user.setUsername(username);
		user.setPassword(this.passwordEncoder.encode(request.password()));
		user.setNickname(StringUtils.hasText(request.nickname()) ? request.nickname().trim() : username);
		try {
			this.userMapper.insert(user);
		}
		catch (DataIntegrityViolationException ex) {
			throw new BizException(ErrorCode.CONFLICT, "用户名已存在");
		}
		this.categoryService.provisionPresetCategories(user.getId());
		return buildAuthResponse(user);
	}

	public AuthResponse login(LoginRequest request) {
		String username = request.username().trim();
		SysUser user = this.userMapper
			.selectOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
		if (user == null || !this.passwordEncoder.matches(request.password(), user.getPassword())) {
			throw new BizException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
		}
		return buildAuthResponse(user);
	}

	public UserInfo getCurrentUser(Long userId) {
		SysUser user = this.userMapper.selectById(userId);
		if (user == null) {
			throw new BizException(ErrorCode.UNAUTHORIZED);
		}
		return toUserInfo(user);
	}

	private AuthResponse buildAuthResponse(SysUser user) {
		String token = this.jwtService.generateToken(user.getId(), user.getUsername());
		return new AuthResponse(token, "Bearer", this.jwtService.expiresInSeconds(), toUserInfo(user));
	}

	private UserInfo toUserInfo(SysUser user) {
		return new UserInfo(user.getId(), user.getUsername(), user.getNickname());
	}

}
