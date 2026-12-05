import React from 'react';
import Svg, { Path } from 'react-native-svg';
import { colors } from '../../theme/colors';
import {
  Star,
  MessageCircle,
  CreditCard,
  MoreHorizontal,
  MoreVertical,
  ChevronLeft,
  ChevronDown,
  ChevronUp,
  ChevronRight,
  Menu,
  Settings,
  User,
  Camera,
  Image,
  Bell,
  Send,
  ShieldAlert,
  Volume2,
  Check,
  X,
  Lock,
  Mail,
  Eye,
  EyeOff,
  HelpCircle,
  FileText,
  RotateCw,
  LogOut,
  Trash2,
  Heart,
  Sparkles,
  QrCode,
  AlertCircle,
  VolumeX,
  Link2,
  Film,
  Play,
  Pause,
  History,
  Search,
  Calendar,
  Clock,
} from 'lucide-react-native';

const PeachIcon: React.FC<{ size?: number; color?: string; strokeWidth?: number }> = ({
  size = 20,
  color = colors.textPrimary,
  strokeWidth = 1.75,
}) => (
  <Svg width={size} height={size} viewBox="0 0 32 32" fill="none">
    <Path d="M16 10.5C12.5 7.5 7.2 8.3 5.4 13.1 2.6 20.6 9.1 28 16 29c6.9-1 13.4-8.4 10.6-15.9-1.8-4.8-7.1-5.6-10.6-2.6Z" stroke={color} strokeWidth={strokeWidth} strokeLinejoin="round" />
    <Path d="M16 10.5c-1.4-3.2-.4-6.2 2.5-8" stroke={color} strokeWidth={strokeWidth} strokeLinecap="round" />
    <Path d="M17.8 8c2.3-3.3 5.4-4.2 8.3-3.2-1 3.1-3.5 5.1-7.3 5.2" stroke={color} strokeWidth={strokeWidth} strokeLinecap="round" strokeLinejoin="round" />
    <Path d="M16 11c-1.2 3.6-1.2 7.5 0 10.4" stroke={color} strokeWidth={strokeWidth} strokeLinecap="round" />
  </Svg>
);

export type IconName =
  | 'peach'
  | 'star'
  | 'chat'
  | 'credit-card'
  | 'more'
  | 'more-vertical'
  | 'back'
  | 'chevron-down'
  | 'chevron-up'
  | 'chevron-right'
  | 'menu'
  | 'settings'
  | 'user'
  | 'camera'
  | 'image'
  | 'bell'
  | 'send'
  | 'shield-alert'
  | 'volume'
  | 'volume-mute'
  | 'check'
  | 'close'
  | 'lock'
  | 'mail'
  | 'eye'
  | 'eye-off'
  | 'help'
  | 'file-text'
  | 'refresh'
  | 'log-out'
  | 'trash'
  | 'heart'
  | 'sparkles'
  | 'qrcode'
  | 'alert'
  | 'link'
  | 'film'
  | 'play'
  | 'pause'
  | 'history'
  | 'search'
  | 'calendar'
  | 'clock';

interface IconProps {
  name: IconName;
  size?: number;
  color?: string;
  strokeWidth?: number;
}

const ICON_MAP: Record<IconName, React.ComponentType<any>> = {
  'peach': PeachIcon,
  'star': Star,
  'chat': MessageCircle,
  'credit-card': CreditCard,
  'more': MoreHorizontal,
  'more-vertical': MoreVertical,
  'back': ChevronLeft,
  'chevron-down': ChevronDown,
  'chevron-up': ChevronUp,
  'chevron-right': ChevronRight,
  'menu': Menu,
  'settings': Settings,
  'user': User,
  'camera': Camera,
  'image': Image,
  'bell': Bell,
  'send': Send,
  'shield-alert': ShieldAlert,
  'volume': Volume2,
  'volume-mute': VolumeX,
  'check': Check,
  'close': X,
  'lock': Lock,
  'mail': Mail,
  'eye': Eye,
  'eye-off': EyeOff,
  'help': HelpCircle,
  'file-text': FileText,
  'refresh': RotateCw,
  'log-out': LogOut,
  'trash': Trash2,
  'heart': Heart,
  'sparkles': Sparkles,
  'qrcode': QrCode,
  'alert': AlertCircle,
  'link': Link2,
  'film': Film,
  'play': Play,
  'pause': Pause,
  'history': History,
  'search': Search,
  'calendar': Calendar,
  'clock': Clock,
};

export const Icon: React.FC<IconProps> = ({
  name,
  size = 20,
  color = colors.textPrimary,
  strokeWidth = 1.75,
}) => {
  const Component = ICON_MAP[name] || Star;
  return <Component size={size} color={color} strokeWidth={strokeWidth} />;
};

export default Icon;
