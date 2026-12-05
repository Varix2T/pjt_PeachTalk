import React, { forwardRef } from 'react';
import { Text as NativeText, type TextProps } from 'react-native';
import { withoutEmoji } from '../../utils/displayText';

interface AppTextProps extends TextProps {
  preserveEmoji?: boolean;
}

// Message content can preserve emoji while other presentation text uses the shared filter.
export const Text = forwardRef<React.ComponentRef<typeof NativeText>, AppTextProps>(function AppText(
  { children, accessibilityLabel, preserveEmoji = false, ...props }, ref,
) {
  return <NativeText {...props} ref={ref}
    accessibilityLabel={accessibilityLabel === undefined || preserveEmoji ? accessibilityLabel : withoutEmoji(accessibilityLabel)}>
    {preserveEmoji ? children : React.Children.map(children, (child) => typeof child === 'string' ? withoutEmoji(child) : child)}
  </NativeText>;
});
