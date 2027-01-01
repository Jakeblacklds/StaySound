import { MaterialLiquidTabBar } from '@/src/components/navigation/MaterialLiquidTabBar';
import { StaticStayIcon } from '@/src/components/ui/StaticStayIcon';
import { useI18n } from '@/src/i18n';
import { typeScale, useTheme } from '@/src/theme';
import type { BottomTabBarProps } from '@react-navigation/bottom-tabs';
import { Tabs } from 'expo-router';
import React from 'react';
import { StyleSheet, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { hasNativePlayerChrome } from '@/modules/player-chrome/src';
import { androidContentLeft } from '@/src/components/player/playerLayout';

export default function TabLayout() {
  const { theme, config } = useTheme();
  const { t } = useI18n();
  const isMaterial3 = config.style === 'material3';
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  // Unfolded, the native tabs stand as a rail on the left; screens start beside it.
  const railLeft = isMaterial3 && hasNativePlayerChrome ? androidContentLeft(width, insets) : 0;

  return (
    <View style={styles.container}>
      <Tabs
        tabBar={isMaterial3 ? (props: BottomTabBarProps) => <MaterialLiquidTabBar {...props} /> : undefined}
        screenOptions={{
          animation: 'fade',
          headerShown: false,
          sceneStyle: railLeft ? [styles.transparentScene, { marginLeft: railLeft }] : styles.transparentScene,
          tabBarActiveTintColor: theme.colors.primary,
          tabBarInactiveTintColor: theme.colors.onSurfaceVariant,
          tabBarStyle: {
            backgroundColor: theme.colors.surface,
            borderTopWidth: 0,
            paddingTop: 8,
            height: 85,
          },
          tabBarLabelStyle: {
            ...typeScale.micro,
          },
        }}>
        <Tabs.Screen
          name="index"
          options={{
            title: t('tabs.home'),
            tabBarIcon: ({ color, focused }) => (
              <StaticStayIcon kind="tab-home" size={26} color={color} state={focused ? 1 : 0} />
            ),
          }}
        />
        <Tabs.Screen
          name="library"
          options={{
            title: t('tabs.library'),
            tabBarIcon: ({ color, focused }) => (
              <StaticStayIcon kind="tab-library" size={26} color={color} state={focused ? 1 : 0} />
            ),
          }}
        />
        <Tabs.Screen
          name="tidal"
          options={{
            title: 'Buscar',
            tabBarIcon: ({ color, focused }) => (
              <StaticStayIcon kind="tab-search" size={26} color={color} state={focused ? 1 : 0} />
            ),
          }}
        />
        <Tabs.Screen
          name="playlists"
          options={{
            title: t('tabs.playlists'),
            tabBarIcon: ({ color, focused }) => (
              <StaticStayIcon kind="tab-playlists" size={26} color={color} state={focused ? 1 : 0} />
            ),
          }}
        />
        <Tabs.Screen
          name="settings"
          options={{
            href: null,
            title: t('tabs.settings'),
            tabBarIcon: ({ color, focused }) => (
              <StaticStayIcon kind="settings" size={26} color={color} state={focused ? 1 : 0} />
            ),
          }}
        />
      </Tabs>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  transparentScene: {
    backgroundColor: 'transparent',
  },
});
