import React from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { motion } from 'framer-motion';
import { motionVariants } from '../theme';
import { useAuth } from '../contexts/AuthContext';
import { hasAdminAccess } from '../utils/roles';

interface ProtectedRouteProps {
  children: React.ReactNode;
  adminOnly?: boolean;
}

const ProtectedRoute: React.FC<ProtectedRouteProps> = ({ children, adminOnly }) => {
  const location = useLocation();
  const { isLoggedIn, role } = useAuth();

  if (!isLoggedIn) {
    return <Navigate to="/login" state={{ from: location.pathname }} replace />;
  }

  if (adminOnly && !hasAdminAccess(role)) {
    return <Navigate to="/" replace />;
  }

  return (
    <motion.div
      variants={motionVariants.fadeIn}
      initial="initial"
      animate="animate"
      exit="exit"
    >
      {children}
    </motion.div>
  );
};

export default ProtectedRoute;
